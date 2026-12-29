package dmmessenger.config;

import java.util.Map;
import java.util.Objects;

/** Optional server-owned access gate; unrelated to the player's Minecraft account login. */
public record AuthenticationOptions(Mode mode, String permission) {
    public enum Mode { DISABLED, PERMISSION, SESSION }

    public static final AuthenticationOptions DEFAULTS =
            new AuthenticationOptions(Mode.DISABLED, "dmmessenger.authenticated");

    public AuthenticationOptions {
        Objects.requireNonNull(mode, "mode");
        if (permission == null || permission.length() > 128
                || !permission.matches("[a-z0-9_-]+(?:\\.[a-z0-9_-]+)+")) {
            throw new ConfigException("Invalid security.authentication.permission: use a lowercase dotted permission without wildcards");
        }
    }

    public static AuthenticationOptions parse(Map<String, Object> raw) {
        Object modeValue = raw.getOrDefault("mode", "disabled");
        Mode mode = switch (modeValue) {
            case String value -> switch (value) {
                case "disabled" -> Mode.DISABLED;
                case "permission" -> Mode.PERMISSION;
                case "session" -> Mode.SESSION;
                default -> throw new ConfigException("Invalid security.authentication.mode: expected disabled, permission or session");
            };
            case null, default -> throw new ConfigException("Expected string: security.authentication.mode");
        };
        Object permissionValue = raw.getOrDefault("permission", DEFAULTS.permission());
        if (!(permissionValue instanceof String permission)) {
            throw new ConfigException("Expected string: security.authentication.permission");
        }
        return new AuthenticationOptions(mode, permission);
    }
}
