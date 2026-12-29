package dmmessenger.groups;

import dmmessenger.format.ChatFormatter;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

public final class GroupAppearance {
    public static final int DEFAULT_COLOR = GroupNames.DEFAULT_COLOR;
    public static final int MAX_RAW_NAME_LENGTH = GroupNames.MAX_RAW_NAME_LENGTH;

    private GroupAppearance() {
    }

    public static Component renderName(String name, int color) {
        return ChatFormatter.parseDecoratedName(name).setStyle(Style.EMPTY.withColor(color));
    }

    public static String plainName(String name) {
        return GroupNames.plainName(name);
    }

    public static int visibleNameLength(String name) {
        return GroupNames.visibleNameLength(name);
    }

    public static Integer parseColor(String hex) {
        return GroupNames.parseColor(hex);
    }

    public static String colorHex(int color) {
        return GroupNames.colorHex(color);
    }
}
