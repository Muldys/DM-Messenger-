package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class PlayerVoiceVolumesTest {
    @TempDir Path directory;

    @Test void muteRestoresThePreviousSliderValueAndSurvivesRestart() throws Exception {
        UUID player = UUID.randomUUID();
        var settings = new PlayerVoiceVolumes();
        assertEquals(100, settings.volume(player));
        settings.set(player, 37);
        assertEquals(0, settings.toggleMuted(player));
        Path file = directory.resolve("volumes.properties");
        settings.save(file);
        var restored = new PlayerVoiceVolumes();
        restored.load(file);
        assertEquals(0, restored.volume(player));
        assertEquals(37, restored.toggleMuted(player));
        restored.set(player, 0);
        assertEquals(37, restored.toggleMuted(player));
    }

    @Test void identitiesStayIndependentAndOnlyRecentPreferencesAreRetained() {
        var settings = new PlayerVoiceVolumes();
        UUID old = UUID.randomUUID(), recent = UUID.randomUUID();
        settings.set(old, 15);
        settings.set(recent, 38);
        for (int i = 0; i < PlayerVoiceVolumes.MAX_PLAYERS - 2; i++) settings.set(UUID.randomUUID(), 20);
        settings.set(recent, 42);
        settings.set(UUID.randomUUID(), 50);
        assertEquals(100, settings.volume(old));
        assertEquals(42, settings.volume(recent));
        assertEquals(PlayerVoiceVolumes.MAX_PLAYERS, settings.snapshot().size());
    }

    @Test void clampsSliderInputAndIgnoresInvalidSavedValues() throws Exception {
        var settings = new PlayerVoiceVolumes();
        UUID player = UUID.randomUUID();
        settings.set(player, -20);
        assertEquals(0, settings.volume(player));
        assertEquals(100, settings.toggleMuted(player));
        settings.set(player, 300);
        assertEquals(100, settings.volume(player));
        Path file = directory.resolve("volumes.properties");
        Files.writeString(file, "bad=value\n" + player + "=45,45\n" + UUID.randomUUID() + "=0,999\n");
        settings.load(file);
        assertEquals(45, settings.volume(player));
        assertEquals(1, settings.snapshot().size());
    }
}
