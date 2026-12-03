package dmmessenger.format;

import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Formats chat templates and user messages with legacy (&) and HEX (&#RRGGBB) codes.
 * Keeps trusted template placeholders isolated from untrusted user message text.
 */
public final class ChatFormatter {
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");
    private static final Pattern NAME_TAG = Pattern.compile("<[^<>]*>");

    public record Context(
            String player,
            String clickPlayer,
            String uuid,
            String prefix,
            String suffix,
            String world,
            String channel,
            String receiver,
            String message,
            boolean allowColor,
            boolean allowHex,
            boolean allowStyle,
            boolean allowGradient
    ) {
        public Context(
                String player, String uuid, String prefix, String suffix,
                String world, String channel, String receiver, String message,
                boolean allowColor, boolean allowHex, boolean allowStyle) {
            this(player, player, uuid, prefix, suffix, world, channel, receiver, message,
                    allowColor, allowHex, allowStyle, allowHex);
        }

        public Context(
                String player, String uuid, String prefix, String suffix,
                String world, String channel, String receiver, String message,
                boolean allowColor, boolean allowHex, boolean allowStyle, boolean allowGradient) {
            this(player, player, uuid, prefix, suffix, world, channel, receiver, message,
                    allowColor, allowHex, allowStyle, allowGradient);
        }
    }

    public Text format(String template, Context ctx) {
        return format(template, ctx, null);
    }

    public Text format(String template, Context ctx, Text channelDisplay) {
        return format(template, ctx, channelDisplay, null);
    }

    /** Keeps structured message content, including voice playback clicks, inside the channel template. */
    public Text format(String template, Context ctx, Text channelDisplay, Text messageDisplay) {
        MutableText root = Text.empty();
        String safeTemplate = template != null ? template : "{message}";
        int msgIndex = safeTemplate.indexOf("{message}");

        if (msgIndex < 0) {
            root.append(formatTemplatePart(safeTemplate, ctx, channelDisplay));
            return root;
        }

        String before = safeTemplate.substring(0, msgIndex);
        String after = safeTemplate.substring(msgIndex + "{message}".length());

        if (!before.isEmpty()) {
            root.append(formatTemplatePart(before, ctx, channelDisplay));
        }
        if (messageDisplay != null) {
            root.append(messageDisplay);
        } else if (ctx.message() != null && !ctx.message().isEmpty()) {
            root.append(parseLegacy(ctx.message(), ctx.allowColor(), ctx.allowHex(), ctx.allowStyle(), ctx.allowGradient()));
        }
        if (!after.isEmpty()) {
            root.append(formatTemplatePart(after, ctx, channelDisplay));
        }
        return root;
    }

    private MutableText formatTemplatePart(String part, Context ctx, Text channelDisplay) {
        if (channelDisplay == null) {
            return resolveTemplatePart(part, ctx, Style.EMPTY, true).text();
        }

        MutableText result = Text.empty();
        Style carryStyle = Style.EMPTY;
        int cursor = 0;
        int channelIndex;
        while ((channelIndex = part.indexOf("{channel}", cursor)) >= 0) {
            ParsedResult segment = resolveTemplatePart(part.substring(cursor, channelIndex), ctx, carryStyle, false);
            result.append(segment.text()).append(channelDisplay.copy());
            carryStyle = segment.endStyle();
            cursor = channelIndex + "{channel}".length();
        }
        return result.append(resolveTemplatePart(part.substring(cursor), ctx, carryStyle, false).text());
    }

    private ParsedResult resolveTemplatePart(String part, Context ctx, Style initialStyle, boolean useLegacyChannel) {
        String time = LocalTime.now().format(TIME_FORMAT);
        Map<String, String> placeholders = Map.of(
                "{uuid}", nullToEmpty(ctx.uuid()),
                "{prefix}", nullToEmpty(ctx.prefix()),
                "{suffix}", nullToEmpty(ctx.suffix()),
                "{world}", nullToEmpty(ctx.world()),
                "{channel}", useLegacyChannel ? nullToEmpty(ctx.channel()) : "{channel}",
                "{time}", time,
                "{receiver}", nullToEmpty(ctx.receiver())
        );

        String resolved = part;
        for (var entry : placeholders.entrySet()) {
            resolved = resolved.replace(entry.getKey(), entry.getValue());
        }

        String playerDisplay = nullToEmpty(ctx.player());
        String clickName = !nullToEmpty(ctx.clickPlayer()).isEmpty() ? ctx.clickPlayer() : playerDisplay;
        int playerIdx = resolved.indexOf("{player}");
        if (playerIdx < 0 || playerDisplay.isEmpty()) {
            String text = resolved.replace("{player}", playerDisplay);
            ParsedResult parsed = parseLegacyWithStyle(text, initialStyle, true, true, true);
            return text.contains("<gradient:")
                    ? new ParsedResult(parseLegacy(text, true, true, true), parsed.endStyle())
                    : parsed;
        }

        MutableText result = Text.empty();
        int cursor = 0;
        Style carryStyle = initialStyle;
        while (playerIdx >= 0) {
            String segment = resolved.substring(cursor, playerIdx);
            if (!segment.isEmpty()) {
                ParsedResult parsed = parseLegacyWithStyle(segment, carryStyle, true, true, true);
                result.append(parsed.text());
                carryStyle = parsed.endStyle();
            }
            Style clickStyle = Style.EMPTY
                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/msg " + clickName + " "));
            MutableText parsedName = playerDisplay.contains("<gradient:")
                    ? parseLegacy(playerDisplay, true, true, true, true)
                    : parseLegacyWithStyle(playerDisplay, carryStyle, true, true, true).text();
            MutableText playerText = Text.empty().setStyle(clickStyle).append(parsedName);
            result.append(playerText);
            cursor = playerIdx + "{player}".length();
            playerIdx = resolved.indexOf("{player}", cursor);
        }
        if (cursor < resolved.length()) {
            ParsedResult parsed = parseLegacyWithStyle(resolved.substring(cursor), carryStyle, true, true, true);
            result.append(parsed.text());
            carryStyle = parsed.endStyle();
        }
        return new ParsedResult(result, carryStyle);
    }

    public static MutableText parseLegacy(String input, boolean allowColor, boolean allowHex, boolean allowStyle) {
        return parseLegacy(input, allowColor, allowHex, allowStyle, allowHex);
    }

    public static MutableText parseLegacy(
            String input, boolean allowColor, boolean allowHex, boolean allowStyle, boolean allowGradient) {
        if (!allowGradient || input == null || !input.contains("<gradient:")) {
            return parseLegacyWithStyle(input, Style.EMPTY, allowColor, allowHex, allowStyle).text();
        }
        MutableText root = Text.empty();
        int idx = 0;
        while (idx < input.length()) {
            int start = input.indexOf("<gradient:", idx);
            if (start < 0) {
                root.append(parseLegacyWithStyle(input.substring(idx), Style.EMPTY, allowColor, allowHex, allowStyle).text());
                break;
            }
            if (start > idx) {
                root.append(parseLegacyWithStyle(input.substring(idx, start), Style.EMPTY, allowColor, allowHex, allowStyle).text());
            }
            int closeTag = input.indexOf('>', start);
            int endTag = closeTag > 0 ? input.indexOf("</gradient>", closeTag + 1) : -1;
            if (closeTag < 0 || endTag < 0) {
                root.append(parseLegacyWithStyle(input.substring(start), Style.EMPTY, allowColor, allowHex, allowStyle).text());
                break;
            }
            String[] colors = input.substring(start + "<gradient:".length(), closeTag).split(":");
            Integer c1 = colors.length >= 2 ? parseRgb(colors[0]) : null;
            Integer c2 = colors.length >= 2 ? parseRgb(colors[1]) : null;
            String body = input.substring(closeTag + 1, endTag);
            if (c1 == null || c2 == null || body.isEmpty()) {
                root.append(Text.literal(input.substring(start, endTag + "</gradient>".length())));
            } else {
                Text styledBody = parseLegacyWithStyle(body, Style.EMPTY, allowColor, allowHex, allowStyle).text();
                appendGradient(root, styledBody, c1, c2);
            }
            idx = endTag + "</gradient>".length();
        }
        return root;
    }

    private static void appendGradient(MutableText root, Text text, int startRgb, int endRgb) {
        String plain = text.getString();
        int length = plain.codePointCount(0, plain.length());
        int[] index = {0};
        text.visit((style, part) -> {
            for (int offset = 0; offset < part.length();) {
                int codePoint = part.codePointAt(offset);
                float fraction = length == 1 ? 0.0f : (float) index[0] / (length - 1);
                Style gradientStyle = style.getColor() != null
                        ? style
                        : style.withColor(interpolateColor(startRgb, endRgb, fraction));
                root.append(Text.literal(Character.toString(codePoint)).setStyle(gradientStyle));
                index[0]++;
                offset += Character.charCount(codePoint);
            }
            return Optional.empty();
        }, Style.EMPTY);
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

    /** Parses the text-only formatting supported in group names. */
    public static MutableText parseDecoratedName(String input) {
        MutableText root = Text.empty();
        if (input == null || input.isEmpty()) {
            return root;
        }

        Deque<NameScope> scopes = new ArrayDeque<>();
        scopes.push(new NameScope("", "", root, null, null));
        Matcher matcher = NAME_TAG.matcher(input);
        int cursor = 0;
        while (matcher.find()) {
            String tag = matcher.group().substring(1, matcher.group().length() - 1);
            NameScope scope = scopes.peek();
            NameScope opened = openNameScope(tag, matcher.group());
            if (tag.equals("reset")) {
                scope.append(input.substring(cursor, matcher.start()));
                while (scopes.size() > 1) {
                    closeNameScope(scopes, true);
                }
                scopes.peek().legacyStyle = Style.EMPTY;
            } else if (scopes.size() > 1 && tag.equals("/" + scope.tag)) {
                scope.append(input.substring(cursor, matcher.start()));
                closeNameScope(scopes, true);
            } else if (opened != null) {
                scope.append(input.substring(cursor, matcher.start()));
                scopes.push(opened);
            } else {
                scope.append(input.substring(cursor, matcher.start()));
                scope.text.append(Text.literal(matcher.group()).setStyle(scope.legacyStyle));
            }
            cursor = matcher.end();
        }
        scopes.peek().append(input.substring(cursor));
        while (scopes.size() > 1) {
            closeNameScope(scopes, false);
        }
        return root;
    }

    private static NameScope openNameScope(String tag, String literal) {
        if (tag.startsWith("gradient:")) {
            String[] colors = tag.substring("gradient:".length()).split(":", -1);
            Integer start = colors.length == 2 ? parseRgb(colors[0]) : null;
            Integer end = colors.length == 2 ? parseRgb(colors[1]) : null;
            return start != null && end != null
                    ? new NameScope("gradient", literal, Text.empty(), start, end)
                    : null;
        }

        Formatting decoration = switch (tag) {
            case "bold" -> Formatting.BOLD;
            case "italic" -> Formatting.ITALIC;
            case "underlined" -> Formatting.UNDERLINE;
            case "strikethrough" -> Formatting.STRIKETHROUGH;
            default -> null;
        };
        if (decoration != null) {
            return new NameScope(tag, literal, Text.empty().setStyle(applyModifier(Style.EMPTY, decoration)), null, null);
        }

        String colorName = tag.startsWith("color:") ? tag.substring("color:".length()) : tag;
        Integer rgb = namedColor(colorName);
        String closingTag = tag.startsWith("color:") ? "color" : tag;
        return rgb != null ? new NameScope(closingTag, literal, Text.empty().setStyle(Style.EMPTY.withColor(rgb)), null, null)
                : null;
    }

    private static Integer namedColor(String name) {
        if (name.startsWith("#")) {
            return parseRgb(name);
        }
        Formatting formatting = Formatting.byName(name);
        return formatting != null && formatting.isColor() && formatting.getName().equals(name)
                ? formatting.getColorValue()
                : null;
    }

    private static void closeNameScope(Deque<NameScope> scopes, boolean closed) {
        NameScope scope = scopes.pop();
        MutableText parent = scopes.peek().text;
        if (scope.startRgb == null) {
            parent.append(scope.text);
        } else if (closed) {
            appendGradient(parent, scope.text, scope.startRgb, scope.endRgb);
        } else {
            parent.append(Text.literal(scope.literal)).append(scope.text);
        }
    }

    private static final class NameScope {
        private final String tag;
        private final String literal;
        private final MutableText text;
        private final Integer startRgb;
        private final Integer endRgb;
        private Style legacyStyle = Style.EMPTY;

        private NameScope(String tag, String literal, MutableText text, Integer startRgb, Integer endRgb) {
            this.tag = tag;
            this.literal = literal;
            this.text = text;
            this.startRgb = startRgb;
            this.endRgb = endRgb;
        }

        private void append(String literal) {
            ParsedResult parsed = parseLegacyWithStyle(literal, legacyStyle, true, true, true);
            text.append(parsed.text());
            legacyStyle = parsed.endStyle();
        }
    }

    private record ParsedResult(MutableText text, Style endStyle) {
    }

    private static ParsedResult parseLegacyWithStyle(String input, Style initialStyle,
                                                     boolean allowColor, boolean allowHex, boolean allowStyle) {
        MutableText root = Text.empty();
        if (input == null || input.isEmpty()) {
            return new ParsedResult(root, initialStyle);
        }

        Style current = initialStyle;
        StringBuilder buffer = new StringBuilder();
        int len = input.length();

        for (int i = 0; i < len; i++) {
            char c = input.charAt(i);
            if (c == '&' && i + 1 < len) {
                char next = input.charAt(i + 1);
                if (next == '#' && i + 7 < len && allowHex) {
                    String hex = input.substring(i + 2, i + 8);
                    Integer rgb = parseHex(hex);
                    if (rgb != null) {
                        flush(root, buffer, current);
                        current = Style.EMPTY.withColor(rgb);
                        i += 7;
                        continue;
                    }
                }
                Formatting fmt = Formatting.byCode(Character.toLowerCase(next));
                if (fmt != null) {
                    if (fmt == Formatting.RESET && (allowColor || allowStyle || allowHex)) {
                        flush(root, buffer, current);
                        current = Style.EMPTY;
                        i++;
                        continue;
                    }
                    if (fmt.isColor() && allowColor) {
                        flush(root, buffer, current);
                        current = Style.EMPTY.withColor(fmt);
                        i++;
                        continue;
                    }
                    if (fmt.isModifier() && allowStyle) {
                        flush(root, buffer, current);
                        current = applyModifier(current, fmt);
                        i++;
                        continue;
                    }
                }
            }
            buffer.append(c);
        }
        flush(root, buffer, current);
        return new ParsedResult(root, current);
    }

    private static void flush(MutableText root, StringBuilder buffer, Style style) {
        if (!buffer.isEmpty()) {
            root.append(Text.literal(buffer.toString()).setStyle(style));
            buffer.setLength(0);
        }
    }

    private static Style applyModifier(Style style, Formatting fmt) {
        return switch (fmt) {
            case OBFUSCATED -> style.withObfuscated(true);
            case BOLD -> style.withBold(true);
            case STRIKETHROUGH -> style.withStrikethrough(true);
            case UNDERLINE -> style.withUnderline(true);
            case ITALIC -> style.withItalic(true);
            default -> style;
        };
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

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }
}
