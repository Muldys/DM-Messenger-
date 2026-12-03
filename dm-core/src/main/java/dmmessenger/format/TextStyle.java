package dmmessenger.format;

import java.util.EnumSet;
import java.util.Set;

/** Explicit text decorations, with absent values inherited from a parent. */
public record TextStyle(Color color, Set<Decoration> decorations) {
    public static final TextStyle EMPTY = new TextStyle(null, Set.of());

    public TextStyle {
        decorations = Set.copyOf(decorations);
    }

    /** A legacy palette name, when present, preserves the named color in rendered output. */
    public record Color(int rgb, String legacyName) {
    }

    public enum Decoration {
        OBFUSCATED, BOLD, STRIKETHROUGH, UNDERLINE, ITALIC
    }

    TextStyle withColor(int rgb) {
        return new TextStyle(new Color(rgb, null), decorations);
    }

    TextStyle withDecoration(Decoration decoration) {
        EnumSet<Decoration> combined = EnumSet.of(decoration);
        combined.addAll(decorations);
        return new TextStyle(color, combined);
    }

    TextStyle inherit(TextStyle parent) {
        Color effectiveColor = color != null ? color : parent.color;
        if (decorations.containsAll(parent.decorations)) {
            return effectiveColor == color ? this : new TextStyle(effectiveColor, decorations);
        }
        EnumSet<Decoration> combined = EnumSet.copyOf(parent.decorations);
        combined.addAll(decorations);
        return new TextStyle(effectiveColor, combined);
    }
}
