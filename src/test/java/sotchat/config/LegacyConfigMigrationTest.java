package sotchat.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyConfigMigrationTest {
    @TempDir Path configRoot;

    @Test void copiesExistingDataWithoutOverwritingNewFiles() throws Exception {
        Path legacy = configRoot.resolve("sotchat");
        Files.createDirectories(legacy.resolve("data"));
        Files.writeString(legacy.resolve("data/sotchat.db"), "existing messages");
        Files.writeString(legacy.resolve("config.yml"), "old settings");
        Path target = configRoot.resolve("dm_messenger");
        Files.createDirectories(target);
        Files.writeString(target.resolve("config.yml"), "new settings");

        assertEquals(target, LegacyConfigMigration.prepare(configRoot));
        assertEquals("existing messages", Files.readString(target.resolve("data/sotchat.db")));
        assertEquals("new settings", Files.readString(target.resolve("config.yml")));
        assertTrue(Files.exists(legacy.resolve("data/sotchat.db")));

        Files.writeString(legacy.resolve("data/sotchat.db"), "changed after migration");
        LegacyConfigMigration.prepare(configRoot);
        assertEquals("existing messages", Files.readString(target.resolve("data/sotchat.db")));
    }
}
