package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class HudPolicyConfigTest {
    @TempDir Path directory;
    @Test void locatorHeadsRequireExplicitServerPermissionAndSurviveVoiceSwitches() throws Exception {
        var loader = new ConfigLoader(directory);
        assertFalse(loader.load().messenger().locatorHeads());
        Path messenger = directory.resolve("messenger.yml");
        Files.writeString(messenger, Files.readString(messenger).replace("locator_heads: false", "locator_heads: true"));
        var allowed = loader.load().messenger();
        assertTrue(allowed.locatorHeads());
        assertTrue(allowed.withChatVoice(true, false).locatorHeads());
        Files.writeString(messenger, Files.readString(messenger).replaceAll("(?m)^locator_heads:.*\\R?", ""));
        assertFalse(loader.load().messenger().locatorHeads(), "Old configuration files must preserve vanilla dots");
    }
}
