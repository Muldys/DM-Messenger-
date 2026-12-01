package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigPathsTest {
    @TempDir Path root;

    @Test void startsFreshWithoutImportingEarlierServerFiles() throws Exception {
        Path legacy = root.resolve("previous_chat_mod");
        Files.createDirectories(legacy.resolve("data"));
        Files.writeString(legacy.resolve("data/previous.db"), "legacy messages");
        Path prior = root.resolve("dm_messenger");
        Files.createDirectories(prior.resolve("data"));
        Files.writeString(prior.resolve("config.yml"), "previous settings");
        Files.writeString(prior.resolve("data/previous.db"), "previous messages");

        Path current = ConfigPaths.serverDirectory(root);
        ConfigSnapshot snapshot = new ConfigLoader(current).load();

        assertEquals(root.resolve("dmmessenger"), current);
        assertTrue(snapshot.permissionDefaults().get("dmmessenger.general"));
        assertFalse(Files.exists(current.resolve("data/previous.db")));
        assertEquals("legacy messages", Files.readString(legacy.resolve("data/previous.db")));
        assertEquals("previous settings", Files.readString(prior.resolve("config.yml")));
        assertEquals("previous messages", Files.readString(prior.resolve("data/previous.db")));
    }
}
