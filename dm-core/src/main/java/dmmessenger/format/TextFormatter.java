package dmmessenger.format;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses the text-only formatting shared by chat messages and group names. */
public final class TextFormatter {
    static final String GRADIENT_OPEN = "<gradient:";
    private static final String GRADIENT_CLOSE = "</gradient>";
    private static final String LEGACY_COLOR_CODES = "0123456789abcdef";
    private static final List<TextStyle.Color> LEGACY_COLORS = List.of(
            new TextStyle.Color(0x000000, "black"),
            new TextStyle.Color(0x0000AA, "dark_blue"),
            new TextStyle.Color(0x00AA00, "dark_green"),
            new TextStyle.Color(0x00AAAA, "dark_aqua"),
            new TextStyle.Color(0xAA0000, "dark_red"),
            new TextStyle.Color(0xAA00AA, "dark_purple"),
            new TextStyle.Color(0xFFAA00, "gold"),
            new TextStyle.Color(0xAAAAAA, "gray"),
            new TextStyle.Color(0x555555, "dark_gray"),
            new TextStyle.Color(0x5555FF, "blue"),
            new TextStyle.Color(0x55FF55, "green"),
            new TextStyle.Color(0x55FFFF, "aqua"),
            new TextStyle.Color(0xFF5555, "red"),
            new TextStyle.Color(0xFF55FF, "light_purple"),
            new TextStyle.Color(0xFFFF55, "yellow"),
            new TextStyle.Color(0xFFFFFF, "white"));
    private static final Pattern NAME_TAG = Pattern.compile("<[^<>]*>");

    private TextFormatter() {
    }

    public static StyledText parseLegacy(
            String input, boolean allowColor, boolean allowHex, boolean allowStyle, boolean allowGradient) {
        if (!allowGradient || input == null || !input.contains(GRADIENT_OPEN)) {
            return parseLegacyWithStyle(input, TextStyle.EMPTY, allowColor, allowHex, allowStyle).text();
        }

        List<StyledText> parts = new ArrayList<>();
        int cursor = 0;
        while (cursor < input.length()) {
            int start = input.indexOf(GRADIENT_OPEN, cursor);
            if (start < 0) {
                parts.add(parseLegacyWithStyle(
                        input.substring(cursor), TextStyle.EMPTY, allowColor, allowHex, allowStyle).text());
                break;
            }
            if (start > cursor) {
                parts.add(parseLegacyWithStyle(
                        input.substring(cursor, start), TextStyle.EMPTY, allowColor, allowHex, allowStyle).text());
            }
            int closeTag = input.indexOf('>', start);
            int endTag = closeTag >= 0 ? input.indexOf(GRADIENT_CLOSE, closeTag + 1) : -1;
            if (endTag < 0) {
                parts.add(parseLegacyWithStyle(
                        input.substring(start), TextStyle.EMPTY, allowColor, allowHex, allowStyle).text());
                break;
            }

            String[] colors = input.substring(start + GRADIENT_OPEN.length(), closeTag).split(":");
            Integer startRgb = colors.length >= 2 ? parseRgb(colors[0]) : null;
            Integer endRgb = colors.length >= 2 ? parseRgb(colors[1]) : null;
            String body = input.substring(closeTag + 1, endTag);
            cursor = endTag + GRADIENT_CLOSE.length();
            if (startRgb == null || endRgb == null || body.isEmpty()) {
                parts.add(StyledText.literal(input.substring(start, cursor), TextStyle.EMPTY));
            } else {
                StyledText styledBody = parseLegacyWithStyle(
                        body, TextStyle.EMPTY, allowColor, allowHex, allowStyle).text();
                appendGradient(parts, styledBody, startRgb, endRgb);
            }
        }
        return StyledText.group(TextStyle.EMPTY, parts);
    }

    private static void appendGradient(List<StyledText> parts, StyledText text, int startRgb, int endRgb) {
        String plain = text.plainText();
        int length = plain.codePointCount(0, plain.length());
        int[] index = {0};
        text.visit((style, part) -> {
            for (int offset = 0; offset < part.length();) {
                int codePoint = part.codePointAt(offset);
                float fraction = length == 1 ? 0.0f : (float) index[0] / (length - 1);
                TextStyle gradientStyle = style.color() != null
                        ? style
                        : style.withColor(interpolateColor(startRgb, endRgb, fraction));
                parts.add(StyledText.literal(Character.toString(codePoint), gradientStyle));
                index[0]++;
                offset += Character.charCount(codePoint);
            }
        });
    }

    private static int interpolateColor(int start, int end, float fraction) {
        int rgb = 0;
        for (int shift = 16; shift >= 0; shift -= 8) {
            int from = (start >> shift) & 0xFF;
            int to = (end >> shift) & 0xFF;
            rgb |= Math.round(from + (to - from) * fraction) << shift;
        }
        return rgb;
    }

    public static StyledText parseDecoratedName(String input) {
        if (input == null || input.isEmpty()) {
            return StyledText.group(TextStyle.EMPTY, List.of());
        }

        Deque<NameScope> scopes = new ArrayDeque<>();
        scopes.push(new NameScope("", "", TextStyle.EMPTY, null, null));
        Matcher matcher = NAME_TAG.matcher(input);
        int cursor = 0;
        while (matcher.find()) {
            String literal = matcher.group();
            String tag = literal.substring(1, literal.length() - 1);
            NameScope scope = scopes.peek();
            scope.append(input.substring(cursor, matcher.start()));
            if (tag.equals("reset")) {
                while (scopes.size() > 1) {
                    closeNameScope(scopes, true);
                }
                scopes.peek().legacyStyle = TextStyle.EMPTY;
            } else if (scopes.size() > 1 && tag.equals("/" + scope.tag)) {
                closeNameScope(scopes, true);
            } else {
                NameScope opened = openNameScope(tag, literal);
                if (opened != null) {
                    scopes.push(opened);
                } else {
                    scope.parts.add(StyledText.literal(literal, scope.legacyStyle));
                }
            }
            cursor = matcher.end();
        }
        scopes.peek().append(input.substring(cursor));
        while (scopes.size() > 1) {
            closeNameScope(scopes, false);
        }
        return scopes.pop().finish();
    }

    private static NameScope openNameScope(String tag, String literal) {
        if (tag.startsWith("gradient:")) {
            String[] colors = tag.substring("gradient:".length()).split(":", -1);
            Integer start = colors.length == 2 ? parseRgb(colors[0]) : null;
            Integer end = colors.length == 2 ? parseRgb(colors[1]) : null;
            return start != null && end != null
                    ? new NameScope("gradient", literal, TextStyle.EMPTY, start, end)
                    : null;
        }

        TextStyle.Decoration decoration = switch (tag) {
            case "bold" -> TextStyle.Decoration.BOLD;
            case "italic" -> TextStyle.Decoration.ITALIC;
            case "underlined" -> TextStyle.Decoration.UNDERLINE;
            case "strikethrough" -> TextStyle.Decoration.STRIKETHROUGH;
            default -> null;
        };
        if (decoration != null) {
            return new NameScope(tag, literal, TextStyle.EMPTY.withDecoration(decoration), null, null);
        }

        boolean colorTag = tag.startsWith("color:");
        String colorName = colorTag ? tag.substring("color:".length()) : tag;
        Integer rgb = namedColor(colorName);
        return rgb != null
                ? new NameScope(colorTag ? "color" : tag, literal, TextStyle.EMPTY.withColor(rgb), null, null)
                : null;
    }

    private static Integer namedColor(String name) {
        if (name.startsWith("#")) {
            return parseRgb(name);
        }
        for (TextStyle.Color color : LEGACY_COLORS) {
            if (name.equals(color.legacyName())) {
                return color.rgb();
            }
        }
        return null;
    }

    private static void closeNameScope(Deque<NameScope> scopes, boolean closed) {
        NameScope scope = scopes.pop();
        List<StyledText> parent = scopes.peek().parts;
        if (scope.startRgb == null) {
            parent.add(scope.finish());
        } else if (closed) {
            appendGradient(parent, scope.finish(), scope.startRgb, scope.endRgb);
        } else {
            parent.add(StyledText.literal(scope.literal, TextStyle.EMPTY));
            parent.add(scope.finish());
        }
    }

    private static final class NameScope {
        private final String tag;
        private final String literal;
        private final TextStyle style;
        private final Integer startRgb;
        private final Integer endRgb;
        private final List<StyledText> parts = new ArrayList<>();
        private TextStyle legacyStyle = TextStyle.EMPTY;

        private NameScope(String tag, String literal, TextStyle style, Integer startRgb, Integer endRgb) {
            this.tag = tag;
            this.literal = literal;
            this.style = style;
            this.startRgb = startRgb;
            this.endRgb = endRgb;
        }

        private void append(String literal) {
            ParsedResult parsed = parseLegacyWithStyle(literal, legacyStyle, true, true, true);
            parts.add(parsed.text());
            legacyStyle = parsed.endStyle();
        }

        private StyledText finish() {
            return StyledText.group(style, parts);
        }
    }

    record ParsedResult(StyledText text, TextStyle endStyle) {
    }

    static ParsedResult parseLegacyWithStyle(String input, TextStyle initialStyle,
                                             boolean allowColor, boolean allowHex, boolean allowStyle) {
        if (input == null || input.isEmpty()) {
            return new ParsedResult(StyledText.group(TextStyle.EMPTY, List.of()), initialStyle);
        }

        List<StyledText> parts = new ArrayList<>();
        TextStyle current = initialStyle;
        StringBuilder buffer = new StringBuilder();
        int len = input.length();

        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '&' && i + 1 < len) {
                char code = Character.toLowerCase(input.charAt(i + 1));
                if (code == '#' && i + 7 < len && allowHex) {
                    Integer rgb = parseHex(input.substring(i + 2, i + 8));
                    if (rgb != null) {
                        flush(parts, buffer, current);
                        current = TextStyle.EMPTY.withColor(rgb);
                        i += 7;
                        continue;
                    }
                }
                if (code == 'r' && (allowColor || allowHex || allowStyle)) {
                    flush(parts, buffer, current);
                    current = TextStyle.EMPTY;
                    i++;
                    continue;
                }
                int colorIndex = LEGACY_COLOR_CODES.indexOf(code);
                if (colorIndex >= 0 && allowColor) {
                    flush(parts, buffer, current);
                    current = new TextStyle(LEGACY_COLORS.get(colorIndex), Set.of());
                    i++;
                    continue;
                }
                TextStyle.Decoration modifier = legacyModifier(code);
                if (modifier != null && allowStyle) {
                    flush(parts, buffer, current);
                    current = current.withDecoration(modifier);
                    i++;
                    continue;
                }
            }
            buffer.append(c);
        }
        flush(parts, buffer, current);
        return new ParsedResult(StyledText.group(TextStyle.EMPTY, parts), current);
    }

    private static TextStyle.Decoration legacyModifier(char code) {
        return switch (code) {
            case 'k' -> TextStyle.Decoration.OBFUSCATED;
            case 'l' -> TextStyle.Decoration.BOLD;
            case 'm' -> TextStyle.Decoration.STRIKETHROUGH;
            case 'n' -> TextStyle.Decoration.UNDERLINE;
            case 'o' -> TextStyle.Decoration.ITALIC;
            default -> null;
        };
    }

    private static void flush(List<StyledText> parts, StringBuilder buffer, TextStyle style) {
        if (!buffer.isEmpty()) {
            parts.add(StyledText.literal(buffer.toString(), style));
            buffer.setLength(0);
        }
    }

    private static Integer parseHex(String hex) {
        if (hex.length() != 6) {
            return null;
        }
        for (int i = 0; i < hex.length(); i++) {
            if ("0123456789abcdefABCDEF".indexOf(hex.charAt(i)) < 0) {
                return null;
            }
        }
        return Integer.parseInt(hex, 16);
    }

    public static Integer parseRgb(String value) {
        if (value == null) {
            return null;
        }
        return parseHex(value.startsWith("#") ? value.substring(1) : value);
    }
}
