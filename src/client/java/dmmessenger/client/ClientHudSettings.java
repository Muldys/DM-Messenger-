package dmmessenger.client;

import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.network.HudPolicyPayload;
import net.minecraft.client.Minecraft;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Local display preferences. Server permission never modifies a saved client preference. */
public final class ClientHudSettings {
    public record Preferences(boolean voiceIndicators, boolean speakerHeads, boolean locatorMarkers) {
        public static final Preferences DEFAULTS = new Preferences(true, true, true);
    }
    private static volatile Preferences preferences = Preferences.DEFAULTS;
    private static volatile boolean serverHeads;
    private static Path file;
    private ClientHudSettings() { }

    public static void initialize(ClientPlatform platform) {
        file = platform.configDirectory().resolve("dm-hud.properties");
        try { preferences = load(file); } catch (IOException ignored) { preferences = Preferences.DEFAULTS; }
        platform.registerReceiver(HudPolicyPayload.ID, (policy, handler) -> {
            if (handler == Minecraft.getInstance().getConnection()) serverHeads = policy.locatorHeads();
        });
        platform.onJoin(handler -> resetServer());
        platform.onDisconnect(handler -> resetServer());
    }
    public static boolean voiceIndicators() { return preferences.voiceIndicators(); }
    public static boolean speakerHeads() { return preferences.speakerHeads(); }
    public static boolean locatorMarkers() { return preferences.locatorMarkers(); }
    public static boolean serverAllowsHeads() { return serverHeads; }
    public static void resetServer() { serverHeads = false; }
    public static void toggleVoiceIndicators() { change(new Preferences(!voiceIndicators(), speakerHeads(), locatorMarkers())); }
    public static void toggleSpeakerHeads() { change(new Preferences(voiceIndicators(), !speakerHeads(), locatorMarkers())); }
    public static void toggleLocatorMarkers() { change(new Preferences(voiceIndicators(), speakerHeads(), !locatorMarkers())); }
    private static void change(Preferences next) {
        preferences = next;
        if (file != null) try { save(file, next); } catch (IOException ignored) { }
    }
    static Preferences load(Path file) throws IOException {
        if (!Files.exists(file)) return Preferences.DEFAULTS;
        var properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) { properties.load(reader); }
        return new Preferences(flag(properties, "voice_indicators"), flag(properties, "speaker_heads"), flag(properties, "locator_markers"));
    }
    private static boolean flag(Properties values, String name) { return !"false".equalsIgnoreCase(values.getProperty(name, "true")); }
    static void save(Path file, Preferences settings) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        var properties = new Properties();
        properties.setProperty("voice_indicators", Boolean.toString(settings.voiceIndicators()));
        properties.setProperty("speaker_heads", Boolean.toString(settings.speakerHeads()));
        properties.setProperty("locator_markers", Boolean.toString(settings.locatorMarkers()));
        Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), "dm-hud-", ".tmp");
        try {
            try (Writer writer = Files.newBufferedWriter(temporary)) { properties.store(writer, "DM Messenger HUD"); }
            try { Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (java.nio.file.AtomicMoveNotSupportedException unsupported) { Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }
}
