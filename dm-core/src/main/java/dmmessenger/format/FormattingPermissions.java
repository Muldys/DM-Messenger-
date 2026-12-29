package dmmessenger.format;

import java.util.Set;
import java.util.function.Predicate;

/** Server-side admission policy for user formatting, independent of trusted server templates. */
public final class FormattingPermissions {
    public enum Scope {
        MESSAGE("dmmessenger.format"), NICKNAME("dmmessenger.customnickname"), PREFIX("dmmessenger.customprefix"), GROUP("dmmessenger.groups");

        private final String prefix;
        Scope(String prefix) { this.prefix = prefix; }
        public String permission(String feature) { return prefix + "." + feature; }
    }

    private static final Set<String> COLORS = Set.of("black", "dark_blue", "dark_green", "dark_aqua",
            "dark_red", "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua",
            "red", "light_purple", "yellow", "white");
    private static final Set<String> STYLES = Set.of("bold", "italic", "underlined", "strikethrough");

    private FormattingPermissions() { }

    /** Re-check live rights when displaying saved nicknames; never reinterpret an untrusted plain-text fallback. */
    public static String nickname(String stored, String realName, Predicate<String> allowed) {
        return nickname(stored, realName, allowed, "");
    }

    public static String nickname(String stored, String realName, Predicate<String> allowed, String marker) {
        if (stored == null || stored.isBlank() || !allowed.test("dmmessenger.customnickname")
                || missing(stored, Scope.NICKNAME, allowed) != null) return realName;
        return marker + stored;
    }

    /** A reset or revoked custom-prefix right restores the trusted permissions-plugin prefix. */
    public static String prefix(String stored, String fallback, Predicate<String> allowed) {
        if (stored == null || stored.isBlank() || !allowed.test("dmmessenger.customprefix")
                || missing(stored, Scope.PREFIX, allowed) != null) return fallback == null ? "" : fallback;
        return Character.isWhitespace(stored.charAt(stored.length() - 1)) ? stored : stored + " ";
    }

    /** Returns the first missing permission, or null. Gradient endpoints do not require solid-color rights. */
    public static String missing(String input, Scope scope, Predicate<String> allowed) {
        if (input == null || input.isEmpty()) return null;
        var rights = new java.util.HashMap<String, Boolean>();
        Predicate<String> granted = node -> rights.computeIfAbsent(node, allowed::test);
        for (int i = 0; i < input.length(); i++) {
            char current = input.charAt(i);
            if (current == '&' && i + 1 < input.length()) {
                char code = Character.toLowerCase(input.charAt(i + 1));
                String feature = null;
                boolean hex = code == '#' && i + 7 < input.length()
                        && TextFormatter.parseRgb(input.substring(i + 2, i + 8)) != null;
                if (hex || "0123456789abcdef".indexOf(code) >= 0) feature = "color";
                else if ("klmno".indexOf(code) >= 0) feature = "style";
                if (feature != null && !granted.test(scope.permission(feature))) {
                    // Retain the old message HEX node as an optional narrower grant.
                    if (!(hex && scope == Scope.MESSAGE && granted.test("dmmessenger.format.hex")))
                        return scope.permission(feature);
                }
            }
            if (current != '<') continue;
            int end = input.indexOf('>', i + 1);
            if (end < 0) continue;
            String tag = input.substring(i + 1, end);
            String feature = null;
            if (tag.startsWith("gradient:")) {
                String[] stops = tag.substring("gradient:".length()).split(":", -1);
                if (stops.length >= 2 && (scope == Scope.MESSAGE || stops.length == 2)
                        && TextFormatter.parseRgb(stops[0]) != null && TextFormatter.parseRgb(stops[1]) != null)
                    feature = "gradient";
            } else if (scope != Scope.MESSAGE) {
                String color = tag.startsWith("color:") ? tag.substring("color:".length()) : tag;
                if (COLORS.contains(color) || (color.startsWith("#") && TextFormatter.parseRgb(color) != null))
                    feature = "color";
                else if (STYLES.contains(tag)) feature = "style";
            }
            if (feature != null && !granted.test(scope.permission(feature))) return scope.permission(feature);
        }
        return null;
    }

    /** Only explicit appearance mutations need appearance rights; default group cyan remains available. */
    public static String missingGroupAction(String action, String value, Predicate<String> allowed) {
        if ("SET_COLOR".equals(action))
            return allowed.test(Scope.GROUP.permission("color")) ? null : Scope.GROUP.permission("color");
        return "CREATE".equals(action) || "RENAME".equals(action) ? missing(value, Scope.GROUP, allowed) : null;
    }
}
