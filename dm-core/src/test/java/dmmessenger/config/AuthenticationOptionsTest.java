package dmmessenger.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AuthenticationOptionsTest {
    @TempDir Path directory;

    @Test void existingSecurityConfigurationsKeepAuthenticationDisabled() {
        assertEquals(AuthenticationOptions.DEFAULTS, SecurityOptions.parse(Map.of()).authentication());
        assertEquals(AuthenticationOptions.Mode.DISABLED, SecurityOptions.DEFAULTS.authentication().mode());
        assertEquals(AuthenticationOptions.DEFAULTS, new SecurityOptions(100, 100, 4096, 2).authentication());
    }

    @Test void explicitModesAndCustomPermissionAreLoaded() {
        assertEquals(new AuthenticationOptions(AuthenticationOptions.Mode.PERMISSION, "custom.login_complete"),
                SecurityOptions.parse(Map.of("authentication",
                        Map.of("mode", "permission", "permission", "custom.login_complete"))).authentication());
        assertEquals(new AuthenticationOptions(AuthenticationOptions.Mode.SESSION, "dmmessenger.authenticated"),
                SecurityOptions.parse(Map.of("authentication", Map.of("mode", "session"))).authentication());
        assertEquals(AuthenticationOptions.DEFAULTS,
                SecurityOptions.parse(Map.of("authentication", Map.of())).authentication());
    }

    @Test void malformedAuthenticationSettingsRejectTheConfiguration() {
        for (Object value : List.of("auto", "Permission", "", true, 1)) {
            assertThrows(ConfigException.class, () -> SecurityOptions.parse(
                    Map.of("authentication", Map.of("mode", value))));
        }
        for (Object value : List.of("*", "auth.*", " auth.ready", "auth.ready ", "Auth.Ready", "auth",
                "auth..ready", ".auth.ready", "auth.ready.", "auth/ready", "a." + "x".repeat(128), true, 1)) {
            assertThrows(ConfigException.class, () -> SecurityOptions.parse(
                    Map.of("authentication", Map.of("permission", value))));
        }
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("authentication", false)));
        var nullMode = new HashMap<String, Object>();
        nullMode.put("mode", null);
        assertThrows(ConfigException.class, () -> AuthenticationOptions.parse(nullMode));
        var nullPermission = new HashMap<String, Object>();
        nullPermission.put("permission", null);
        assertThrows(ConfigException.class, () -> AuthenticationOptions.parse(nullPermission));
    }

    @Test void localizedDefaultsAndCommentLanguageChangesPreserveAuthenticationValues() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        assertEquals(AuthenticationOptions.DEFAULTS, loader.load().security().authentication());
        Path security = directory.resolve("security.yml");
        String content = Files.readString(security).replace("mode: disabled", "mode: session")
                .replace("permission: dmmessenger.authenticated", "permission: custom.authenticated");
        Files.writeString(security, content);
        var expected = new AuthenticationOptions(AuthenticationOptions.Mode.SESSION, "custom.authenticated");
        assertEquals(expected, loader.load().security().authentication());
        assertEquals(expected, loader.changeCommentLanguage("ru").security().authentication());
        String russian = Files.readString(security);
        assertTrue(russian.contains("Серверная блокировка функций DM до авторизации"));
        assertEquals(expected, loader.changeCommentLanguage("en").security().authentication());
    }

    @Test void legacyFileWithoutAuthenticationSectionStillLoadsAndRetainsExistingLimits() throws Exception {
        var loader = new ConfigLoader(directory, "en", Locale.ENGLISH);
        loader.load();
        Path security = directory.resolve("security.yml");
        String legacy = "schema_version: 1\nrate_limits_enabled: false\nplayer_budget_percent: 73\n";
        Files.writeString(security, legacy);
        SecurityOptions loaded = loader.load().security();
        assertEquals(AuthenticationOptions.DEFAULTS, loaded.authentication());
        assertFalse(loaded.rateLimitsEnabled());
        assertEquals(73, loaded.playerBudgetPercent());
        assertEquals(loaded, loader.load().security());
    }
}
