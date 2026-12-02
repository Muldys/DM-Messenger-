package dmmessenger.groups;

import dmmessenger.format.ChatFormatter;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

import java.util.Locale;

public final class GroupAppearance {
    public static final int DEFAULT_COLOR = 0x55FFFF;
    public static final int MAX_RAW_NAME_LENGTH = 512;

    private GroupAppearance() {
    }

    public static Text renderName(String name, int color) {
        return ChatFormatter.parseDecoratedName(name).setStyle(Style.EMPTY.withColor(color));
    }

    public static String plainName(String name) {
        return ChatFormatter.parseDecoratedName(name).getString();
    }

    public static int visibleNameLength(String name) {
        String plain = plainName(name);
        return plain.codePointCount(0, plain.length());
    }

    public static Integer parseColor(String hex) {
        return ChatFormatter.parseRgb(hex);
    }

    public static String colorHex(int color) {
        return String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF);
    }
}
