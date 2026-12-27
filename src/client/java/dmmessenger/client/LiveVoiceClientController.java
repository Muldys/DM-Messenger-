package dmmessenger.client;

import dmmessenger.DMMessenger;
import dmmessenger.client.audio.LiveVoiceAudioEngine;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.client.network.PlasmoFramePayload;
import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.client.ui.MessengerScreen;
import dmmessenger.client.ui.PlayerVolumesScreen;
import dmmessenger.messenger.PlayerVoiceVolumes;
import dmmessenger.voice.plasmo.PlasmoVoiceClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;

/** Live voice has its own lifecycle, independent of the messenger's text negotiation. */
public final class LiveVoiceClientController {
    private static volatile Session session;
    private static volatile boolean muted, deafened, external;
    private static final PlayerVoiceVolumes volumes = new PlayerVoiceVolumes();
    private static Path volumesPath;
    private static KeyBinding pushToTalk, settings, playerVolumes;
    private static boolean voiceKeyHeld;
    private static String heldBinding = "";
    private static UUID conversationScope;
    private static Set<UUID> conversationSpeakers = Set.of();

    private LiveVoiceClientController() { }

    public static void initialize(ClientPlatform hooks) {
        // A saved hands-free mode starts muted after launching the game.
        muted = VoiceAudioEngine.get().liveVoiceToggleMode();
        volumesPath = hooks.configDirectory().resolve("dm-player-volumes.properties");
        try { volumes.load(volumesPath); }
        catch (Exception error) { DMMessenger.LOGGER.warn("Cannot load player voice volumes", error); }
        external = hooks.externalVoiceClientInstalled();
        if (external) {
            DMMessenger.LOGGER.info("DM live voice deferred to the installed voice client");
            return;
        }
        hooks.registerPayload(PlasmoFramePayload.ID, PlasmoFramePayload.CODEC);
        hooks.registerReceiver(PlasmoFramePayload.ID, (payload, handler) -> {
            var current = session;
            if (current != null && current.handler == handler) current.transport.acceptTcp(payload.bytes(), current.remoteHost);
        });
        hooks.onJoin(handler -> {
            reset();
            session = new Session(hooks, handler);
        });
        hooks.onDisconnect(handler -> { if (session != null && session.handler == handler) reset(); });
        pushToTalk = hooks.registerKeyBinding(new KeyBinding("key.dmmessenger.ptt", InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_LEFT_ALT, "category.dmmessenger"));
        settings = hooks.registerKeyBinding(new KeyBinding("key.dmmessenger.voice_settings", InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_V, "category.dmmessenger"));
        playerVolumes = hooks.registerKeyBinding(new KeyBinding("key.dmmessenger.player_volumes", InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_B, "category.dmmessenger"));
        hooks.onTick(client -> {
            while (playerVolumes.wasPressed()) {
                if (client.player != null && client.currentScreen == null) client.setScreen(new PlayerVolumesScreen());
            }
            while (settings.wasPressed()) {
                if (client.player != null && client.currentScreen == null) client.setScreen(MessengerScreen.audioSettings());
            }
            Session current = session;
            boolean voiceInput = client.player != null && client.isWindowFocused();
            if (!voiceInput || !pushToTalk.getBoundKeyTranslationKey().equals(heldBinding)) voiceKeyHeld = false;
            boolean gameInput = client.player != null && client.currentScreen == null && client.isWindowFocused();
            while (pushToTalk.wasPressed()) {
                if (gameInput && current != null && current.transport.ready()
                        && VoiceAudioEngine.get().liveVoiceToggleMode()) toggleMuted();
            }
            if (current == null || current.handler != client.getNetworkHandler()) return;
            if (client.player != null) current.transport.setLocalPlayer(client.player.getUuid());
            for (int count = 0; count < 64; count++) {
                byte[] packet = current.outbox.poll();
                if (packet == null) break;
                if (hooks.canSend(PlasmoFramePayload.ID)) hooks.send(current.handler, new PlasmoFramePayload(packet));
            }
            boolean monitor = client.isWindowFocused() && client.currentScreen instanceof MessengerScreen screen
                    && screen.microphoneMonitorVisible();
            current.audio.setCaptureMode(current.transport.ready() && !muted && !deafened && !serverMuted()
                    && !ClientCallStore.transitionPending()
                    && voiceInput && (VoiceAudioEngine.get().liveVoiceToggleMode() || voiceKeyHeld), monitor);
            Map<UUID, Float> gains = new HashMap<>();
            if (!deafened && client.world != null && client.player != null) {
                // The exact advertised radius of each source is applied by the audio engine.
                for (var player : client.world.getPlayers()) {
                    if (player != client.player) gains.put(player.getUuid(), (float) Math.sqrt(player.squaredDistanceTo(client.player)));
                }
            }
            current.audio.setSpatialDistances(gains);
        });
    }

    public static boolean muted() { return muted; }
    /** Observe physical transitions before GUI widgets consume them; never consume the input itself. */
    public static void voiceKeyEvent(int key, int scanCode, int action) {
        if (pushToTalk != null && pushToTalk.matchesKey(key, scanCode)) rememberVoiceKey(action);
    }
    public static void voiceMouseEvent(int button, int action) {
        if (pushToTalk != null && pushToTalk.matchesMouse(button)) rememberVoiceKey(action);
    }
    private static void rememberVoiceKey(int action) {
        heldBinding = pushToTalk.getBoundKeyTranslationKey();
        voiceKeyHeld = action != GLFW.GLFW_RELEASE;
    }
    public static boolean deafened() { return deafened; }
    public static boolean connected() { return !external && session != null && session.transport.ready(); }
    public static boolean transmitting() { return session != null && session.audio.transmitting(); }
    public static boolean speaking() { return session != null && session.audio.speaking(); }
    /** Immutable snapshot of audible remote speech, with a short audio-level hangover. */
    public static Set<UUID> speakingPlayers() {
        var current = session;
        return current == null || deafened ? Set.of() : current.audio.speakingPlayers();
    }
    public static double microphoneLevelDb() { return session != null ? session.audio.inputLevelDb() : Double.NaN; }
    public static String microphoneMonitorError() { return session != null ? session.audio.lastError() : ""; }
    public static boolean serverMuted() { return session != null && session.transport.serverMuted() || ClientCallStore.serverMuted(); }
    public static void setConversationScope(UUID scope, Set<UUID> speakers) {
        Set<UUID> stable = scope == null ? Set.of() : Set.copyOf(speakers);
        if (java.util.Objects.equals(conversationScope, scope) && stable.equals(conversationSpeakers)) return;
        conversationScope = scope; conversationSpeakers = stable;
        var current = session;
        if (current != null) {
            current.audio.setConversationScope(scope, stable);
            current.transport.setConversationScope(scope, stable);
        }
    }
    public static void toggleMode() {
        VoiceAudioEngine.get().setLiveVoiceToggleMode(!VoiceAudioEngine.get().liveVoiceToggleMode());
    }
    public static void toggleMuted() { muted = !muted; updateState(); }
    public static void toggleDeafened() { deafened = !deafened; updateState(); }
    private static void updateState() {
        ClientCallStore.syncSelfState(muted, deafened);
        var current = session;
        if (current == null) return;
        current.transport.setState(muted, deafened);
        if (muted || deafened) current.audio.setTransmitting(false);
        if (deafened) current.audio.reset();
    }

    public static String status() {
        if (external) return "External voice client";
        var current = session;
        if (current == null) return "Disconnected";
        String error = current.audio.lastError();
        return error.isEmpty() ? (current.transport.ready() ? "Connected" : "Waiting for voice server") : error;
    }

    public static int playerVolume(UUID id) { return volumes.volume(id); }
    public static void playerVolume(UUID id, int value) {
        volumes.set(id, value);
        if (session != null) session.audio.setPlayerVolume(id, volumes.volume(id));
    }

    public static void togglePlayerMuted(UUID id) {
        int volume = volumes.toggleMuted(id);
        if (session != null) session.audio.setPlayerVolume(id, volume);
        savePlayerVolumes();
    }

    public static void savePlayerVolumes() {
        if (volumesPath == null) return;
        try { volumes.save(volumesPath); }
        catch (Exception error) { DMMessenger.LOGGER.warn("Cannot save player voice volumes", error); }
    }

    private static void reset() {
        var previous = session;
        session = null;
        conversationScope = null; conversationSpeakers = Set.of();
        if (previous != null) { previous.audio.close(); previous.transport.close(); previous.outbox.clear(); }
    }

    private static final class Session {
        final ClientPlayNetworkHandler handler;
        final String remoteHost;
        final ArrayBlockingQueue<byte[]> outbox = new ArrayBlockingQueue<>(128);
        final LiveVoiceAudioEngine audio;
        final PlasmoVoiceClient transport;
        Session(ClientPlatform hooks, ClientPlayNetworkHandler handler) {
            this.handler = handler;
            var remote = handler.getConnection().getAddress();
            remoteHost = remote instanceof InetSocketAddress inet ? inet.getHostString() : "127.0.0.1";
            audio = new LiveVoiceAudioEngine(this::sendAudio, this::endAudio);
            transport = new PlasmoVoiceClient(packet -> outbox.offer(packet),
                    frame -> { if (!deafened) audio.receive(frame); }, audio::end,
                    message -> DMMessenger.LOGGER.info("DM live voice: {}", message));
            transport.setState(muted, deafened);
            audio.setConversationScope(conversationScope, conversationSpeakers);
            transport.setConversationScope(conversationScope, conversationSpeakers);
            volumes.snapshot().forEach(audio::setPlayerVolume);
        }
        private void sendAudio(byte[] opus) { transport.sendAudio(opus); }
        private void endAudio() { transport.endAudio(); }
    }
}
