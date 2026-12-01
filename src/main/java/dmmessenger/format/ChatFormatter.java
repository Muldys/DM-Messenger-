package dmmessenger.format;

import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

/**
 * Formats chat templates and user messages with legacy (&) and HEX (&#RRGGBB) codes.
 * Keeps trusted template placeholders isolated from untrusted user message text.
 */
public final class ChatFormatter {
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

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
        MutableText root = Text.empty();
        String safeTemplate = template != null ? template : "{message}";
        int msgIndex = safeTemplate.indexOf("{message}");

        if (msgIndex < 0) {
            root.append(formatTemplatePart(safeTemplate, ctx));
            return root;
        }

        String before = safeTemplate.substring(0, msgIndex);
        String after = safeTemplate.substring(msgIndex + "{message}".length());

        if (!before.isEmpty()) {
            root.append(formatTemplatePart(before, ctx));
        }
        if (ctx.message() != null && !ctx.message().isEmpty()) {
            root.append(parseLegacy(ctx.message(), ctx.allowColor(), ctx.allowHex(), ctx.allowStyle(), ctx.allowGradient()));
        }
        if (!after.isEmpty()) {
            root.append(formatTemplatePart(after, ctx));
        }
        return root;
    }

    private MutableText formatTemplatePart(String part, Context ctx) {
        String time = LocalTime.now().format(TIME_FORMAT);
        Map<String, String> placeholders = Map.of(
                "{uuid}", nullToEmpty(ctx.uuid()),
                "{prefix}", nullToEmpty(ctx.prefix()),
                "{suffix}", nullToEmpty(ctx.suffix()),
                "{world}", nullToEmpty(ctx.world()),
                "{channel}", nullToEmpty(ctx.channel()),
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
            return parseLegacy(resolved.replace("{player}", playerDisplay), true, true, true);
        }

        MutableText result = Text.empty();
        int cursor = 0;
        Style carryStyle = Style.EMPTY;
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
            result.append(parseLegacyWithStyle(resolved.substring(cursor), carryStyle, true, true, true).text());
        }
        return result;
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
            Integer c1 = colors.length >= 2 ? parseHex(colors[0].replace("#", "")) : null;
            Integer c2 = colors.length >= 2 ? parseHex(colors[1].replace("#", "")) : null;
            String body = input.substring(closeTag + 1, endTag);
            if (c1 == null || c2 == null || body.isEmpty()) {
                root.append(Text.literal(input.substring(start, endTag + "</gradient>".length())));
            } else {
                appendGradient(root, body, c1, c2);
            }
            idx = endTag + "</gradient>".length();
        }
        return root;
    }

    private static void appendGradient(MutableText root, String text, int startRgb, int endRgb) {
        int len = text.length();
        int r1 = (startRgb >> 16) & 0xFF, g1 = (startRgb >> 8) & 0xFF, b1 = startRgb & 0xFF;
        int r2 = (endRgb >> 16) & 0xFF, g2 = (endRgb >> 8) & 0xFF, b2 = endRgb & 0xFF;
        for (int i = 0; i < len; i++) {
            float t = len == 1 ? 0.0f : (float) i / (len - 1);
            int r = Math.round(r1 + (r2 - r1) * t);
            int g = Math.round(g1 + (g2 - g1) * t);
            int b = Math.round(b1 + (b2 - b1) * t);
            int rgb = (r << 16) | (g << 8) | b;
            root.append(Text.literal(String.valueOf(text.charAt(i))).setStyle(Style.EMPTY.withColor(rgb)));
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
        for (int i = 0; i < hex.length(); i++) {
            if (Character.digit(hex.charAt(i), 16) < 0) {
                return null;
            }
        }
        return Integer.parseInt(hex, 16);
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }
}
