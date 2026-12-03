package dmmessenger.groups;

import dmmessenger.format.TextFormatter;

import java.util.Locale;

public final class GroupNames {
    public static final int DEFAULT_COLOR = 0x55FFFF;
    public static final int MAX_RAW_NAME_LENGTH = 512;
    public static final int MAX_NAME_LENGTH = 16;

    private GroupNames() {
    }

    public static String normalizeName(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_RAW_NAME_LENGTH) {
            return null;
        }
        String visible = plainName(trimmed);
        if (visible.isBlank() || visible.codePoints().anyMatch(Character::isISOControl)
                || visible.codePointCount(0, visible.length()) > MAX_NAME_LENGTH) {
            return null;
        }
        return trimmed;
    }

    public static String plainName(String name) {
        return TextFormatter.parseDecoratedName(name).plainText();
    }

    public static int visibleNameLength(String name) {
        String plain = plainName(name);
        return plain.codePointCount(0, plain.length());
    }

    public static Integer parseColor(String hex) {
        return TextFormatter.parseRgb(hex);
    }

    public static String colorHex(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
    }
}
