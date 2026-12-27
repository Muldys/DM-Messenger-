package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LiveVoiceConfigLoaderTest {
    @TempDir Path directory;

    @Test void createsLocalizedDefaultsWithoutEditingThePrimaryConfig() throws Exception {
        String primary = "# Keep this administrator comment\nconfig_language: ru\ndatabase: {file: old.db}\n";
        Files.writeString(directory.resolve("config.yml"), primary);
        assertEquals(LiveVoiceOptions.DEFAULTS, LiveVoiceConfigLoader.load(directory));
        assertEquals(primary, Files.readString(directory.resolve("config.yml")));
        String created = Files.readString(file());
        assertTrue(created.contains("перезапустите сервер"));
        assertTrue(created.contains("отдельно от TCP"));
        assertFalse(Files.exists(directory.resolve("old.db")));
    }

    @Test void persistedEnglishChoiceOverridesJvmLanguageSetting() throws Exception {
        Files.writeString(directory.resolve("config.yml"), "config_language: en\n");
        LiveVoiceConfigLoader.load(directory);
        assertTrue(Files.readString(file()).contains("Restart the server"));
        assertFalse(Files.readString(file()).contains("перезапустите"));
    }

    @Test void readsConfiguredValuesAndNeverRewritesAnExistingFile() throws Exception {
        String source = "# Administrator settings: keep exactly\n"
                + "enabled: true # manual comment\nbind_host: '127.0.0.1'\nport: 25566\n"
                + "public_host: 'voice.example.org'\npublic_port: 25567\nmax_distance: 64\n"
                + "mtu: 1200\nmax_packets_per_second: 80\nsession_timeout_seconds: 45\n";
        Files.writeString(file(), source);
        var options = LiveVoiceConfigLoader.load(directory);
        assertEquals(new LiveVoiceOptions(true, "127.0.0.1", 25566, "voice.example.org", 25567,
                64, 1200, 80, 45), options);
        assertEquals(25567, options.advertisedPort());
        assertEquals(options, LiveVoiceConfigLoader.load(directory));
        assertEquals(source, Files.readString(file()));
    }

    @Test void missingSettingsUseDefaultsWithoutOverwritingAdministratorContent() throws Exception {
        String source = "# Only enable the feature\nenabled: true\n";
        Files.writeString(file(), source);
        var options = LiveVoiceConfigLoader.load(directory);
        assertTrue(options.enabled());
        assertEquals(32, options.maxDistance());
        assertEquals(24454, options.advertisedPort());
        assertEquals(source, Files.readString(file()));
    }

    @Test void refusesImplicitBooleanAndNumericCoercionAndInvalidBounds() throws Exception {
        for (String invalid : new String[]{
                "enabled: 'true'", "enabled: yes", "enabled: 1", "enabled: null",
                "port: '24454'", "port: 24.0", "port: 024454", "port: 0x5f86", "port: 0",
                "port: 65536", "port: 99999999999999999999999", "public_port: -1",
                "max_distance: 0", "max_distance: 129", "max_distance: .nan",
                "mtu: 511", "mtu: 1401", "max_packets_per_second: 49", "max_packets_per_second: 251",
                "session_timeout_seconds: 9", "session_timeout_seconds: 121",
                "bind_host: ''", "bind_host: 0", "public_host: null", "public_host: 'bad host'",
                "public_host: ' bad.example.org'", "public_host: \"bad\\n.example.org\"",
                "enabled: [true]", "unknown_option: true", "[true, false]", "null"}) {
            Files.writeString(file(), invalid + "\n");
            assertThrows(ConfigException.class, () -> LiveVoiceConfigLoader.load(directory), invalid);
            assertEquals(invalid + "\n", Files.readString(file()), invalid);
        }
    }

    @Test void rejectsDuplicateKeysAndUnsafeYamlWithoutChangingTheFile() throws Exception {
        for (String source : new String[]{"enabled: true\nenabled: false\n",
                "enabled: !!java/object:java.lang.Boolean {}\n",
                "bind_host: &recursive {child: *recursive}\n"}) {
            Files.writeString(file(), source);
            assertThrows(ConfigException.class, () -> LiveVoiceConfigLoader.load(directory));
            assertEquals(source, Files.readString(file()));
        }
    }

    @Test void validatesDirectlyConstructedOptionsForNonYamlCallers() {
        assertThrows(ConfigException.class, () -> new LiveVoiceOptions(false, null, 24454, "", 0, 32, 1024, 100, 30));
        assertThrows(ConfigException.class, () -> new LiveVoiceOptions(false, "0.0.0.0", 24454, "", 0, 129, 1024, 100, 30));
        assertEquals(24454, LiveVoiceOptions.DEFAULTS.advertisedPort());
    }

    @Test void simpleTransportUsesDefaultsAndRequiresTheGlobalSwitch() throws Exception {
        var disabled = LiveVoiceConfigLoader.loadSimple(directory);
        assertFalse(disabled.enabled());
        assertFalse(disabled.transport().enabled());
        assertEquals(24455, disabled.transport().port());
        assertEquals(24455, disabled.transport().advertisedPort());
        String oldConfig = "# Old live voice configuration\nenabled: true\n";
        Files.writeString(file(), oldConfig);
        var enabled = LiveVoiceConfigLoader.loadSimple(directory);
        assertTrue(enabled.enabled());
        assertTrue(enabled.transport().enabled());
        assertEquals(32, enabled.transport().maxDistance());
        assertEquals(oldConfig, Files.readString(file()));
    }

    @Test void simpleTransportInheritsPolicyButHasIndependentPorts() throws Exception {
        String source = "# Keep both comments and settings\nenabled: true\nbind_host: '127.0.0.1'\n"
                + "port: 25000\npublic_host: 'voice.example.org'\npublic_port: 25001\n"
                + "simple_enabled: true\nsimple_port: 25002\nsimple_public_port: 25003\n"
                + "max_distance: 64\nmtu: 1200\nmax_packets_per_second: 80\nsession_timeout_seconds: 45\n";
        Files.writeString(file(), source);
        var simple = LiveVoiceConfigLoader.loadSimple(directory);
        assertTrue(simple.enabled());
        assertEquals(new LiveVoiceOptions(true, "127.0.0.1", 25002, "voice.example.org", 25003,
                64, 1200, 80, 45), simple.transport());
        assertEquals(25003, simple.transport().advertisedPort());
        assertEquals(25000, LiveVoiceConfigLoader.load(directory).port());
        assertEquals(source, Files.readString(file()));
    }

    @Test void simpleSwitchDoesNotDisablePlasmoAndGlobalSwitchDisablesBoth() throws Exception {
        Files.writeString(file(), "enabled: true\nsimple_enabled: false\n");
        assertTrue(LiveVoiceConfigLoader.load(directory).enabled());
        assertFalse(LiveVoiceConfigLoader.loadSimple(directory).enabled());
        Files.writeString(file(), "enabled: false\nsimple_enabled: true\n");
        assertFalse(LiveVoiceConfigLoader.load(directory).enabled());
        assertFalse(LiveVoiceConfigLoader.loadSimple(directory).enabled());
    }

    @Test void validatesSimpleValuesThroughBothLoadersEvenWhileDisabled() throws Exception {
        for (String invalid : new String[]{"simple_enabled: 'true'", "simple_enabled: yes", "simple_enabled: null",
                "simple_port: '24455'", "simple_port: 0", "simple_port: 65536", "simple_port: -1",
                "simple_port: 024455", "simple_port: 24.0", "simple_port: 9999999999999999999999",
                "simple_public_port: -1", "simple_public_port: 65536", "simple_public_port: '0'"}) {
            String source = "enabled: false\n" + invalid + "\n";
            Files.writeString(file(), source);
            assertThrows(ConfigException.class, () -> LiveVoiceConfigLoader.load(directory), invalid);
            assertThrows(ConfigException.class, () -> LiveVoiceConfigLoader.loadSimple(directory), invalid);
            assertEquals(source, Files.readString(file()));
        }
    }

    @Test void rejectsConflictingLocalPortsOnlyWhenBothTransportsAreActive() throws Exception {
        String conflict = "enabled: true\nport: 24454\nsimple_port: 24454\n";
        Files.writeString(file(), conflict);
        assertThrows(ConfigException.class, () -> LiveVoiceConfigLoader.load(directory));
        assertThrows(ConfigException.class, () -> LiveVoiceConfigLoader.loadSimple(directory));
        assertEquals(conflict, Files.readString(file()));
        Files.writeString(file(), conflict + "simple_enabled: false\n");
        assertTrue(LiveVoiceConfigLoader.load(directory).enabled());
        assertFalse(LiveVoiceConfigLoader.loadSimple(directory).enabled());
        Files.writeString(file(), "enabled: false\nport: 24454\nsimple_port: 24454\n");
        assertFalse(LiveVoiceConfigLoader.loadSimple(directory).enabled());
        Files.writeString(file(), "enabled: true\npublic_port: 25565\nsimple_public_port: 25565\n");
        assertTrue(LiveVoiceConfigLoader.loadSimple(directory).enabled());
    }

    @Test void directlyConstructedSimpleOptionsKeepAnUnambiguousEnabledState() {
        assertThrows(NullPointerException.class, () -> new SimpleVoiceOptions(false, null));
        assertThrows(ConfigException.class, () -> new SimpleVoiceOptions(true, LiveVoiceOptions.DEFAULTS));
    }

    private Path file() { return directory.resolve(LiveVoiceConfigLoader.FILE); }
}
