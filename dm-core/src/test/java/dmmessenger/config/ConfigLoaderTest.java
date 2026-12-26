package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ConfigLoaderTest {
    @TempDir Path directory;

    @Test void databaseMessagesUpgradeOnlyExactLegacyDefaultsWithoutRewritingValues() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        ConfigSnapshot defaults = loader.load();
        String oldStatus = "DM Messenger: SQLite {sqlite}; каналов: {channels}; согласованных клиентов: {clients}.";
        String oldRestart = "DM Messenger: изменение параметров SQLite требует перезапуска. Конфигурация не применена.";
        replace("messages.yml", defaults.message("command.status"), oldStatus);
        replace("messages.yml", defaults.message("command.reload.restart"), oldRestart);
        ConfigSnapshot upgraded = loader.load();
        assertEquals(defaults.message("command.status"), upgraded.message("command.status"));
        assertEquals(defaults.message("command.reload.restart"), upgraded.message("command.reload.restart"));
        String source = Files.readString(directory.resolve("messages.yml"));
        assertTrue(source.contains(oldStatus));
        assertTrue(source.contains(oldRestart));

        String customStatus = "My database {sqlite} / {database} / {schema}";
        String customRestart = "Custom SQLite maintenance notice";
        replace("messages.yml", oldStatus, customStatus);
        replace("messages.yml", oldRestart, customRestart);
        ConfigSnapshot custom = loader.load();
        assertEquals(customStatus, custom.message("command.status"));
        assertEquals(customRestart, custom.message("command.reload.restart"));
    }

    @Test void mysqlOptionsPreserveSecretsAndLocalizedComments() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        assertEquals("sqlite", loader.load().database().backend());
        replace("config.yml", "type: sqlite", "type: mysql");
        replace("config.yml", "mysql_password: \"\"", "mysql_password: 'private#value:42'");
        replace("config.yml", "mysql_port: 3306", "mysql_port: 3307");
        DatabaseOptions options = loader.load().database();
        assertEquals("mysql", options.backend());
        assertEquals(3307, options.mysqlPort());
        assertEquals("private#value:42", options.mysqlPassword());
        assertFalse(options.toString().contains(options.mysqlPassword()));
        assertEquals(options, loader.changeCommentLanguage("ru").database());
        assertTrue(Files.readString(directory.resolve("config.yml")).contains("TCP-порт MySQL"));
        String content = Files.readString(directory.resolve("config.yml"));
        loader.load();
        assertEquals(content, Files.readString(directory.resolve("config.yml")));
    }

    @Test void legacyDatabaseSettingsGainDefaultsWithoutChangingSqlite() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path config = directory.resolve("config.yml");
        String content = Files.readString(config).replaceAll("(?m)^  (type|mysql_[a-z_]+|pool_size|worker_threads|connection_timeout_ms):[^\\r\\n]*\\r?\\n", "");
        Files.writeString(config, content);
        assertEquals(new DatabaseOptions("data/dmmessenger.db", 5000, 1024), loader.load().database());
        assertTrue(Files.readString(config).contains("type: sqlite"));
        assertTrue(Files.readString(config).contains("mysql_password: \"\""));
    }

    @Test void rejectsUnsupportedDatabaseAndPoolSettingsBeforeRewriting() throws Exception {
        ConfigLoader loader = new ConfigLoader(directory);
        loader.load();
        Path config = directory.resolve("config.yml");
        String valid = Files.readString(config);
        for (String invalid : List.of(valid.replace("type: sqlite", "type: unknown"),
                valid.replace("worker_threads: 4", "worker_threads: 5"),
                valid.replace("mysql_port: 3306", "mysql_port: 0"),
                valid.replace("mysql_database: \"dmmessenger\"", "mysql_database: 'invalid?query=yes'"))) {
            Files.writeString(config, invalid);
            assertThrows(ConfigException.class, loader::load);
            assertEquals(invalid, Files.readString(config));
        }
    }

    @Test void restoresWorkerContextLoaderAfterValidAndInvalidYaml() throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        ClassLoader workerLoader = new ClassLoader(null) { };
        try {
            thread.setContextClassLoader(workerLoader);
            var loader = new ConfigLoader(directory);
            assertEquals(6, loader.load().channels().size());
            assertSame(workerLoader, thread.getContextClassLoader());
            loader.setChatVoice(false, false);
            assertFalse(loader.load().messenger().localChatVoice());
            assertSame(workerLoader, thread.getContextClassLoader());
            Files.writeString(directory.resolve("channels.yml"), "schema_version: 1\nschema_version: 1\n");
            assertThrows(ConfigException.class, loader::load);
            assertSame(workerLoader, thread.getContextClassLoader());
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @Test void nicknameMarkerDefaultsToEmptyAndPersistsAcrossReloadAndVoiceChanges() throws Exception {
        var loader = new ConfigLoader(directory);
        assertEquals("", loader.load().customNicknamePrefix());
        replace("config.yml", "custom_nickname_prefix: \"\"", "custom_nickname_prefix: \"#\"");
        var config = loader.load();
        assertEquals("#", config.customNicknamePrefix());
        assertEquals("#", config.withChatVoice(false, false).customNicknamePrefix());
        assertEquals("#", loader.changeCommentLanguage("ru").customNicknamePrefix());
    }

    @Test void olderConfigGetsDocumentedNicknameSettingWithoutChangingValues() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        Path config = directory.resolve("config.yml");
        Files.writeString(config, Files.readString(config).replaceAll("(?m)^custom_nickname_prefix:.*\\R", ""));
        assertEquals("", loader.load().customNicknamePrefix());
        assertTrue(Files.readString(config).contains("custom_nickname_prefix: \"\"  #"));
        String saved = Files.readString(config);
        loader.load();
        assertEquals(saved, Files.readString(config));
    }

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

    @Test void canExplicitlyEnableAuthorizedModerationForUnmodifiedClients() throws Exception {
        var loader = new ConfigLoader(directory);
        loader.load();
        replace("channels.yml", "exposure: modded_only", "exposure: vanilla_allowed");
        assertEquals("vanilla_allowed", loader.load().channels().get("admin").exposure());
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

    @Test void formattingPermissionDefaultsCanBeEnabledIndependently() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        Set<String> formatting = Set.of("dmmessenger.format.color", "dmmessenger.format.hex",
                "dmmessenger.format.gradient", "dmmessenger.format.style", "dmmessenger.customnickname.color",
                "dmmessenger.customnickname.gradient", "dmmessenger.customnickname.style", "dmmessenger.groups.color",
                "dmmessenger.groups.gradient", "dmmessenger.groups.style");
        ConfigSnapshot before = loader.load();
        for (String node : formatting) {
            assertEquals(false, before.permissionDefaults().get(node), node);
            replace("permissions.yml", node + ": false", node + ": true");
        }
        ConfigSnapshot after = loader.load();
        for (String node : formatting) assertEquals(true, after.permissionDefaults().get(node), node);
        for (String node : List.of("dmmessenger.customnickname", "dmmessenger.group.admin.delete")) {
            assertEquals(false, after.permissionDefaults().get(node), node);
        }
    }

    @Test void existingConfigsReceiveMissingFormattingDefaultsAndKeepCustomSettings() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path permissionsFile = directory.resolve("permissions.yml");
        Files.writeString(permissionsFile, "schema_version: 1\ndefaults: {dmmessenger.format.color: true,}\n# server policy\n");
        Path messagesFile = directory.resolve("messages.yml");
        String oldMessages = Files.readString(messagesFile).replaceAll("(?m)^  format\\.no_permission:.*\\R", "")
                + "  custom.notice: |- # custom text\n    An existing notice\n# server messages\n";
        Files.writeString(messagesFile, oldMessages);

        ConfigSnapshot after = loader.load();
        assertEquals(true, after.permissionDefaults().get("dmmessenger.format.color"));
        assertEquals(false, after.permissionDefaults().get("dmmessenger.groups.color"));
        assertEquals("An existing notice", after.message("custom.notice"));
        assertTrue(after.message("format.no_permission").contains("{permission}"));
        String permissions = Files.readString(permissionsFile);
        String messages = Files.readString(messagesFile);
        assertTrue(permissions.contains("dmmessenger.groups.style: false"));
        assertTrue(permissions.contains("dmmessenger.format.color: true,}"));
        assertTrue(permissions.endsWith("# server policy\n"));
        assertTrue(messages.contains("|- # custom text\n    An existing notice"));
        assertTrue(messages.contains("format.no_permission:"));
        assertTrue(messages.contains("# server messages\n"));
        assertEquals(after, loader.load());
        assertEquals(permissions, Files.readString(permissionsFile));
        assertEquals(messages, Files.readString(messagesFile));
    }

    @Test void migratesMissingTransportSectionsWithLocalizedComments() throws Exception {
        var loader = new ConfigLoader(directory, "ru", Locale.ENGLISH);
        loader.load();
        Path security = directory.resolve("security.yml");
        Files.writeString(security,
                "schema_version: 1\r\nrate_limits_enabled: false # server note\r\n# настройки сервера 🌐\r\n");

        var options = loader.load().security();
        assertFalse(options.rateLimitsEnabled());
        assertEquals(SecurityOptions.DEFAULTS.transport(), options.transport());
        assertEquals(SecurityOptions.DEFAULTS.rateLimits(), options.rateLimits());
        String migrated = Files.readString(security);
        assertTrue(migrated.contains("rate_limits_enabled: false # server note\r\n# настройки сервера 🌐\r\n"));
        assertTrue(migrated.contains("assembly_quota_bytes: 8388608  # Общая память для сборки Paper"));
        assertTrue(migrated.contains("packet_bytes:  # Байты входящих пакетов"));
        assertFalse(migrated.contains("hello:"));
        assertFalse(migrated.replace("\r\n", "").contains("\n"));
        assertEquals(options, loader.load().security());
        assertEquals(migrated, Files.readString(security));
    }

    @Test void migratesPartialTransportFlowMapsAndKeepsValuesAndNotes() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path security = directory.resolve("security.yml");
        Files.writeString(security, """
                schema_version: 1
                transport: {malformed_penalty_seconds: 0,} # short penalty
                rate_limits: {
                  packet: {enabled: false, player_burst: 256,}, # managed by admin
                  hello: {player_burst: 3}}
                """);

        var options = loader.load().security();
        assertEquals(new SecurityOptions.Transport(8_388_608, 5, 0), options.transport());
        assertEquals(new SecurityOptions.Budget(false, 256, 64, 16_384, 8_192), options.rateLimits().get("packet"));
        assertEquals(3, options.rateLimits().get("hello").playerBurst());
        String migrated = Files.readString(security);
        assertTrue(migrated.contains("malformed_penalty_seconds: 0,} # short penalty"));
        assertTrue(migrated.contains("enabled: false, player_burst: 256,}, # managed by admin"));
        assertTrue(migrated.contains("packet_bytes: {  # Incoming mod payload bytes"));
        assertTrue(migrated.contains("player_per_second: 64,  # Tokens refilled"));
        assertEquals(options, loader.load().security());
        assertEquals(migrated, Files.readString(security));
    }

    @Test void invalidTransportSettingsDoNotRewriteSecurityFile() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path security = directory.resolve("security.yml");
        String invalid = "schema_version: 1\ntransport: {assembly_quota_bytes: 0} # invalid\n";
        Files.writeString(security, invalid);

        assertThrows(ConfigException.class, loader::load);
        assertEquals(invalid, Files.readString(security));
    }

    @Test void transportDefaultsDoNotChangeSharedYamlAnchors() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path security = directory.resolve("security.yml");
        Files.writeString(security, """
                schema_version: 1
                transport: &shared {malformed_penalty_seconds: 10} # keep shared YAML
                notes: *shared
                """);

        assertEquals(new SecurityOptions.Transport(8_388_608, 5, 10), loader.load().security().transport());
        String migrated = Files.readString(security);
        assertTrue(migrated.contains("transport: &shared {malformed_penalty_seconds: 10} # keep shared YAML\nnotes: *shared\n"));
        assertTrue(migrated.contains("packet_bytes:"));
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
