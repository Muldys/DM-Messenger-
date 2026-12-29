package dmmessenger.client;

import dmmessenger.client.DMMessengerClient;
import com.mojang.blaze3d.platform.InputConstants;
import dmmessenger.DMMessenger;
import dmmessenger.client.audio.LiveVoiceAudioEngine;
import dmmessenger.client.audio.VoiceAudioEngine;
import dmmessenger.client.network.PlasmoFramePayload;
import dmmessenger.client.network.SimpleVoicePayload;
import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.client.ui.MessengerScreen;
import dmmessenger.client.ui.PlayerVolumesScreen;
import dmmessenger.messenger.PlayerVoiceVolumes;
import dmmessenger.messenger.MicrophoneTalkState;
import dmmessenger.voice.plasmo.PlasmoVoiceClient;
import dmmessenger.voice.simple.SimpleVoiceClient;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.AbstractClientPlayer;

/** Live voice has its own lifecycle, independent of the messenger's text negotiation. */
public final class LiveVoiceClientController {
    private static volatile Session session;
    private static volatile boolean muted, deafened, external;
    private static MicrophoneTalkState talkState = new MicrophoneTalkState(false, false, 0);
    private static final PlayerVoiceVolumes volumes = new PlayerVoiceVolumes();
    private static Path volumesPath;
    private static KeyMapping pushToTalk, settings, playerVolumes;
    private static boolean voiceKeyHeld;
    private static String heldBinding = "";
    private static UUID conversationScope;
    private static Set<UUID> conversationSpeakers = Set.of();
    private static boolean conversationHearProximity;

    private LiveVoiceClientController() { }

    public static void initialize(ClientPlatform hooks) {
        // A saved hands-free mode starts muted after launching the game.
        muted = VoiceAudioEngine.get().liveVoiceToggleMode();
        talkState = new MicrophoneTalkState(VoiceAudioEngine.get().liveVoiceToggleMode(), muted, System.nanoTime());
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
            if (current != null && current.handler == handler) current.acceptPlasmo(payload.bytes());
        });
        for (String channel : SimpleVoicePayload.channels()) hooks.registerPayload(SimpleVoicePayload.type(channel), SimpleVoicePayload.codec(channel));
        for (String channel : SimpleVoiceClient.INCOMING) hooks.registerReceiver(SimpleVoicePayload.type(channel), (payload, handler) -> {
            var current = session;
            if (current != null && current.handler == handler) current.acceptSimple(payload.channel(), payload.bytes());
        });
        hooks.onJoin(handler -> {
            reset();
            session = new Session(hooks, handler);
        });
        hooks.onDisconnect(handler -> { if (session != null && session.handler == handler) reset(); });
        pushToTalk = hooks.registerKeyBinding(new KeyMapping("key.dmmessenger.ptt", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_LALT, DMMessengerClient.KEY_CATEGORY));
        settings = hooks.registerKeyBinding(new KeyMapping("key.dmmessenger.voice_settings", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_V, DMMessengerClient.KEY_CATEGORY));
        playerVolumes = hooks.registerKeyBinding(new KeyMapping("key.dmmessenger.player_volumes", InputConstants.Type.KEYBOARD,
                InputConstants.KEY_B, DMMessengerClient.KEY_CATEGORY));
        hooks.onTick(client -> {
            while (playerVolumes.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) client.gui.setScreen(new PlayerVolumesScreen());
            }
            while (settings.consumeClick()) {
                if (client.player != null && client.gui.screen() == null) client.gui.setScreen(MessengerScreen.audioSettings());
            }
            Session current = session;
            long now = System.nanoTime();
            talkState.setToggleMode(VoiceAudioEngine.get().liveVoiceToggleMode(), now);
            refreshMute(now);
            boolean voiceInput = client.player != null && client.isWindowActive();
            if (!voiceInput || !pushToTalk.saveString().equals(heldBinding)) voiceKeyHeld = false;
            // Physical transitions are handled immediately, before Minecraft queues keybind clicks.
            while (pushToTalk.consumeClick()) { }
            if (current == null || current.handler != client.getConnection()) return;
            current.tick(hooks, client.player == null ? null : client.player.getUUID(), now);
            updateCapture(now);
            Map<UUID, Float> gains = new HashMap<>();
            if (!deafened && client.level != null && client.player != null) {
                // The exact advertised radius of each source is applied by the audio engine.
                for (var player : client.level.players()) {
                    if (player != client.player) gains.put(player.getUUID(), (float) Math.sqrt(player.distanceToSqr(client.player)));
                }
            }
            current.audio.setSpatialDistances(gains);
        });
    }

    public static boolean muted() { return muted; }
    /** Observe physical transitions before GUI widgets consume them; never consume the input itself. */
    public static void voiceKeyEvent(net.minecraft.client.input.KeyEvent event, int action) {
        if (pushToTalk != null && pushToTalk.matches(event)) rememberVoiceKey(action);
    }
    public static void voiceMouseEvent(net.minecraft.client.input.MouseButtonInfo info, int action) {
        if (pushToTalk != null && pushToTalk.matchesMouse(new net.minecraft.client.input.MouseButtonEvent(0, 0, info))) rememberVoiceKey(action);
    }
    private static void rememberVoiceKey(int action) {
        boolean pressed = action == InputConstants.PRESS && !voiceKeyHeld;
        heldBinding = pushToTalk.saveString();
        voiceKeyHeld = action != InputConstants.RELEASE;
        long now = System.nanoTime();
        if (!voiceKeyHeld) talkState.released(now);
        var client = net.minecraft.client.Minecraft.getInstance();
        if (pressed && VoiceAudioEngine.get().liveVoiceToggleMode() && client.player != null
                && client.gui.screen() == null && client.isWindowActive() && connected()) toggleMuted();
        else updateCapture(now);
    }
    private static void updateCapture(long now) {
        var current = session;
        var client = net.minecraft.client.Minecraft.getInstance();
        if (current == null || current.handler != client.getConnection()) return;
        boolean allowed = client.player != null && client.isWindowActive() && current.ready()
                && !deafened && !serverMuted() && !ClientCallStore.transitionPending();
        boolean monitor = client.isWindowActive() && client.gui.screen() instanceof MessengerScreen screen
                && screen.microphoneMonitorVisible();
        current.audio.setCaptureMode(talkState.transmit(voiceKeyHeld, allowed, now), monitor);
    }
    public static boolean deafened() { return deafened; }
    public static boolean connected() { return !external && session != null && session.ready(); }
    public static boolean supportsDmVoiceScopes() {
        return session == null || session.selection.protocol() != VoiceTransportSelection.Protocol.SIMPLE;
    }
    public static boolean transmitting() { return session != null && session.audio.transmitting(); }
    public static boolean speaking() { return session != null && session.audio.speaking(); }
    /** Immutable snapshot of audible remote speech, with a short audio-level hangover. */
    public static Set<UUID> speakingPlayers() {
        var current = session;
        return current == null || deafened ? Set.of() : current.audio.speakingPlayers();
    }
    public static double microphoneLevelDb() { return session != null ? session.audio.inputLevelDb() : Double.NaN; }
    public static String microphoneMonitorError() { return session != null ? session.audio.lastError() : ""; }
    public static String noiseSuppressionError() { return session != null ? session.audio.suppressionError() : ""; }
    public static boolean serverMuted() { return session != null && session.serverMuted() || ClientCallStore.serverMuted(); }
    public static void setConversationScope(UUID scope, Set<UUID> speakers) {
        setConversationScope(scope, speakers, false);
    }
    public static void setConversationScope(UUID scope, Set<UUID> speakers, boolean hearProximity) {
        Set<UUID> stable = scope == null ? Set.of() : Set.copyOf(speakers);
        hearProximity = scope != null && hearProximity;
        if (java.util.Objects.equals(conversationScope, scope) && stable.equals(conversationSpeakers)
                && conversationHearProximity == hearProximity) return;
        conversationScope = scope; conversationSpeakers = stable;
        conversationHearProximity = hearProximity;
        talkState.resetPtt();
        var current = session;
        if (current != null) {
            current.audio.setTransmitting(false);
            current.audio.setConversationScope(scope, stable, hearProximity);
            current.setConversationScope(scope, stable, hearProximity);
        }
    }
    public static void toggleMode() {
        VoiceAudioEngine.get().setLiveVoiceToggleMode(!VoiceAudioEngine.get().liveVoiceToggleMode());
        long now = System.nanoTime();
        talkState.setToggleMode(VoiceAudioEngine.get().liveVoiceToggleMode(), now);
        refreshMute(now);
        updateCapture(now);
    }
    public static void toggleMuted() {
        long now = System.nanoTime();
        talkState.toggleMuted(now);
        refreshMute(now);
        updateCapture(now);
    }
    private static void refreshMute(long now) {
        boolean next = talkState.muted(now);
        if (next != muted) { muted = next; updateState(); }
    }
    public static void toggleDeafened() { deafened = !deafened; updateState(); }
    private static void updateState() {
        ClientCallStore.syncSelfState(muted, deafened);
        var current = session;
        if (current == null) return;
        current.setState(muted, deafened);
        if (muted || deafened) current.audio.setTransmitting(false);
        if (deafened) current.audio.reset();
    }

    public static String status() {
        if (external) return "External voice client";
        var current = session;
        if (current == null) return "Disconnected";
        String error = current.audio.lastError();
        return error.isEmpty() ? (current.ready() ? "Connected" : "Waiting for voice server") : error;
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
        talkState.resetPtt();
        voiceKeyHeld = false;
        conversationScope = null; conversationSpeakers = Set.of();
        conversationHearProximity = false;
        if (previous != null) previous.close();
    }

    private static final class Session {
        private record Control(boolean simple, String channel, byte[] payload) { }
        final ClientPacketListener handler;
        final String remoteHost;
        final ArrayBlockingQueue<Control> outbox = new ArrayBlockingQueue<>(128);
        final VoiceTransportSelection selection = new VoiceTransportSelection(System.nanoTime());
        final LiveVoiceAudioEngine audio;
        final PlasmoVoiceClient transport;
        private volatile SimpleVoiceClient simple;
        private volatile boolean closed;
        Session(ClientPlatform hooks, ClientPacketListener handler) {
            this.handler = handler;
            var remote = handler.getConnection().getRemoteAddress();
            remoteHost = remote instanceof InetSocketAddress inet ? inet.getHostString() : "127.0.0.1";
            audio = new LiveVoiceAudioEngine(this::sendAudio, this::endAudio);
            transport = new PlasmoVoiceClient(packet -> outbox.offer(new Control(false, "plasmo:voice/v2", packet)),
                    frame -> { if (!closed && !deafened && selection.protocol() != VoiceTransportSelection.Protocol.SIMPLE) audio.receive(frame); },
                    frame -> { if (!closed && selection.protocol() != VoiceTransportSelection.Protocol.SIMPLE) audio.end(frame); },
                    message -> DMMessenger.LOGGER.info("DM live voice: {}", message));
            transport.setState(muted, deafened);
            audio.setConversationScope(conversationScope, conversationSpeakers, conversationHearProximity);
            transport.setConversationScope(conversationScope, conversationSpeakers, conversationHearProximity);
            volumes.snapshot().forEach(audio::setPlayerVolume);
        }
        private synchronized void tick(ClientPlatform hooks, UUID player, long now) {
            if (closed) return;
            transport.setLocalPlayer(player);
            if (simple != null) {
                simple.setLocalPlayer(player);
                if (selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE && !simple.ready()) simple.requestSecret();
            }
            if (selection.probeSimple(now, hooks.canSend(PlasmoFramePayload.ID))) ensureSimple().requestSecret();
            if (selection.protocol() == VoiceTransportSelection.Protocol.PLASMO && simple != null) { simple.close(); simple = null; }
            for (int count = 0; count < 64; count++) {
                Control packet = outbox.poll(); if (packet == null) break;
                if (packet.simple()) {
                    if (selection.protocol() != VoiceTransportSelection.Protocol.PLASMO)
                        hooks.sendVoiceControl(handler, new SimpleVoicePayload(packet.channel(), packet.payload()));
                } else if (selection.protocol() != VoiceTransportSelection.Protocol.SIMPLE && hooks.canSend(PlasmoFramePayload.ID))
                    hooks.send(handler, new PlasmoFramePayload(packet.payload()));
            }
        }
        private synchronized void acceptPlasmo(byte[] payload) {
            if (closed || payload.length == 0 || !selection.plasmo()) return;
            if (simple != null) { simple.close(); simple = null; }
            transport.acceptTcp(payload, remoteHost);
        }
        private synchronized void acceptSimple(String channel, byte[] payload) {
            if (closed || payload.length == 0 || selection.protocol() == VoiceTransportSelection.Protocol.PLASMO) return;
            if (channel.equals("voicechat:secret")) {
                if (payload.length < 41 || !selection.simple()) return;
                transport.close();
            }
            if (selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE) ensureSimple().acceptTcp(channel, payload, remoteHost);
        }
        private synchronized SimpleVoiceClient ensureSimple() {
            var value = simple;
            if (value != null) return value;
            value = new SimpleVoiceClient(packet -> outbox.offer(new Control(true, packet.channel(), packet.payload())),
                    frame -> {
                        if (!closed && !deafened && selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE)
                            audio.receive(new PlasmoVoiceClient.AudioFrame(frame.sourcePlayerId(), frame.sourceSessionId(),
                                    frame.sequence(), frame.distance(), frame.opus()), frame.groupAudio());
                    }, frame -> {
                        if (!closed && selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE)
                            audio.end(new PlasmoVoiceClient.StreamEnd(frame.sourcePlayerId(), frame.sourceSessionId(), frame.sequence()));
                    }, message -> DMMessenger.LOGGER.info("DM Simple voice: {}", message));
            value.setState(muted, deafened);
            var player = net.minecraft.client.Minecraft.getInstance().player;
            if (player != null) value.setLocalPlayer(player.getUUID());
            simple = value; return value;
        }
        private boolean ready() { var value = simple; return !closed && (selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE ? value != null && value.ready() : transport.ready()); }
        private boolean serverMuted() { var value = simple; return selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE ? value != null && value.serverMuted() : transport.serverMuted(); }
        private void setState(boolean muted, boolean deafened) {
            transport.setState(muted, deafened); var value = simple; if (value != null) value.setState(muted, deafened);
        }
        private void setConversationScope(UUID scope, Set<UUID> members, boolean hearProximity) {
            transport.setConversationScope(scope, members, hearProximity);
        }
        private void sendAudio(byte[] opus) {
            if (selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE) { var value = simple; if (value != null) value.sendAudio(opus); }
            else transport.sendAudio(opus);
        }
        private void endAudio() {
            if (selection.protocol() == VoiceTransportSelection.Protocol.SIMPLE) { var value = simple; if (value != null) value.endAudio(); }
            else transport.endAudio();
        }
        private synchronized void close() {
            closed = true; audio.close(); transport.close(); if (simple != null) simple.close(); outbox.clear();
        }
    }
}
