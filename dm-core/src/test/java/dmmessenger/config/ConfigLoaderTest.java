package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {
    @TempDir Path directory;

    @Test void createsAllDefaultsAndKeepsRefreshAt49() throws Exception {
        ConfigSnapshot config = new ConfigLoader(directory).load();
        assertEquals(6, config.channels().size());
        assertEquals(2, config.tabs().size());
        assertEquals("refresh", config.reportButtons().get(49));
        try (var files = Files.list(directory)) { assertEquals(8, files.count()); }
        assertEquals(SecurityOptions.DEFAULTS, config.security());
    }

    @Test void rejectsUnsafeSecurityBudgets() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("security.yml", "player_budget_percent: 100", "player_budget_percent: 0");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void acceptsBothYamlOnOffRepresentations() {
        assertTrue(ConfigLoader.onOff("on"));
        assertFalse(ConfigLoader.onOff("off"));
        assertTrue(ConfigLoader.onOff(true));
        assertFalse(ConfigLoader.onOff(false));
        assertThrows(ConfigException.class, () -> ConfigLoader.onOff("yes"));
    }

    @Test void cannotExposeAdminToUnmodifiedClients() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("channels.yml", "exposure: modded_only", "exposure: vanilla_allowed");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void rejectsDuplicateKeysAndLeavesEarlierSnapshotIntact() throws Exception {
        var loader = new ConfigLoader(directory);
        ConfigSnapshot earlier = loader.load();
        Files.writeString(directory.resolve("channels.yml"), "schema_version: 1\nschema_version: 1\n");
        assertThrows(ConfigException.class, loader::load);
        assertEquals("modded_only", earlier.channels().get("admin").exposure());
    }

    @Test void rejectsYamlJavaConstruction() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        Files.writeString(directory.resolve("channels.yml"), "!!java.net.URL ['https://example.com']");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void rejectsDatabasePathTraversal() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("config.yml", "data/dmmessenger.db", "../outside.db");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void rejectsOldPermissionNamespace() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("permissions.yml", "dmmessenger.general: true", "previous_chat_mod.general: true");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void rejectsOldPermissionInChannel() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("channels.yml", "read_permission: dmmessenger.general", "read_permission: previous_chat_mod.general");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void cannotMoveRefreshButton() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("reports.yml", "slot: 49", "slot: 48");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void explicitAdministrativeDefaultsCannotBeEnabled() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("permissions.yml", "dmmessenger.admin: false", "dmmessenger.admin: true");
        assertThrows(ConfigException.class, loader::load);
    }

    @Test void snapshotCollectionsAreImmutable() {
        var config = new ConfigLoader(directory).load();
        assertThrows(UnsupportedOperationException.class, () -> config.channels().clear());
        assertThrows(UnsupportedOperationException.class, () -> config.tabs().getFirst().channels().clear());
    }

    @Test void unknownDefaultChannelIsRejected() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("tabs.yml", "default_channel: local", "default_channel: missing");
        assertThrows(ConfigException.class, loader::load);
    }

    private void replace(String file, String from, String to) throws Exception {
        Path path = directory.resolve(file);
        Files.writeString(path, Files.readString(path).replace(from, to));
    }
}
