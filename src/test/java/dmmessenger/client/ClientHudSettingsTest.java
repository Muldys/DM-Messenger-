package dmmessenger.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class ClientHudSettingsTest {
    @TempDir Path directory;
    @Test void newProfilesKeepAllThreeHudElementsVisible() throws Exception {
        assertEquals(new ClientHudSettings.Preferences(true, true, true), ClientHudSettings.load(directory.resolve("missing.properties")));
    }
    @Test void threeIndependentPreferencesSurviveAtomicSaveAndReload() throws Exception {
        Path file = directory.resolve("dm-hud.properties");
        var saved = new ClientHudSettings.Preferences(false, true, false);
        ClientHudSettings.save(file, saved);
        assertEquals(saved, ClientHudSettings.load(file));
        saved = new ClientHudSettings.Preferences(true, false, true);
        ClientHudSettings.save(file, saved);
        assertEquals(saved, ClientHudSettings.load(file));
        try (var files = Files.list(directory)) { assertEquals(1, files.count()); }
    }
    @Test void partialExistingPreferencesKeepNewElementsVisibleAndCannotGrantServerPermission() throws Exception {
        Path file = directory.resolve("dm-hud.properties");
        Files.writeString(file, "voice_indicators=false\nlocator_heads=true\n");
        assertEquals(new ClientHudSettings.Preferences(false, true, true), ClientHudSettings.load(file));
        ClientHudSettings.resetServer();
        assertFalse(ClientHudSettings.serverAllowsHeads());
    }
}
