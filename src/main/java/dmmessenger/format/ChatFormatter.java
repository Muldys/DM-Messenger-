package dmmessenger.format;

import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.time.Clock;

/** Renders chat formatting as Minecraft text. */
public final class ChatFormatter {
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
        ChatTemplate.Context context = ctx == null ? null : new ChatTemplate.Context(
                ctx.player(), ctx.clickPlayer(), ctx.uuid(), ctx.prefix(), ctx.suffix(), ctx.world(),
                ctx.channel(), ctx.receiver(), ctx.message(),
                ctx.allowColor(), ctx.allowHex(), ctx.allowStyle(), ctx.allowGradient());
        ChatTemplate.Part result = ChatTemplate.format(
                template, context, channelDisplay != null, messageDisplay != null, Clock.systemDefaultZone());
        return renderTemplate(result, channelDisplay, messageDisplay);
    }

    private static Text renderTemplate(ChatTemplate.Part part, Text channelDisplay, Text messageDisplay) {
        return switch (part) {
            case ChatTemplate.Group group -> {
                MutableText result = Text.empty();
                for (ChatTemplate.Part child : group.parts()) {
                    result.append(renderTemplate(child, channelDisplay, messageDisplay));
                }
                yield result;
            }
            case ChatTemplate.Styled styled -> render(styled.text());
            case ChatTemplate.Player player -> Text.empty()
                    .setStyle(Style.EMPTY.withClickEvent(
                            new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/msg " + player.clickName() + " ")))
                    .append(render(player.text()));
            case ChatTemplate.Display display -> switch (display) {
                case CHANNEL -> channelDisplay.copy();
                case MESSAGE -> messageDisplay;
            };
        };
    }

    public static MutableText parseLegacy(String input, boolean allowColor, boolean allowHex, boolean allowStyle) {
        return parseLegacy(input, allowColor, allowHex, allowStyle, allowHex);
    }

    public static MutableText parseLegacy(
            String input, boolean allowColor, boolean allowHex, boolean allowStyle, boolean allowGradient) {
        return render(TextFormatter.parseLegacy(input, allowColor, allowHex, allowStyle, allowGradient));
    }

    public static MutableText parseDecoratedName(String input) {
        return render(TextFormatter.parseDecoratedName(input));
    }

    public static MutableText notice(String input) {
        return render(NoticeText.parse(input));
    }

    public static MutableText reportNotification(String input) {
        return render(NoticeText.parseReportNotification(input));
    }

    public static MutableText translatableNotice(String key, String fallback) {
        Text prefix = Text.literal(NoticeText.PREFIX).styled(style -> style.withColor(NoticeText.PREFIX_COLOR));
        return Text.translatableWithFallback(key, "%s " + fallback, prefix);
    }

    public static Integer parseRgb(String value) {
        return TextFormatter.parseRgb(value);
    }

    private static MutableText render(StyledText text) {
        MutableText result = Text.literal(text.literal()).setStyle(renderStyle(text.style()));
        for (StyledText child : text.children()) {
            result.append(render(child));
        }
        return result;
    }

    private static Style renderStyle(TextStyle source) {
        Style result = Style.EMPTY;
        TextStyle.Color color = source.color();
        if (color != null) {
            result = color.legacyName() != null
                    ? result.withColor(Formatting.byName(color.legacyName()))
                    : result.withColor(color.rgb());
        }
        for (TextStyle.Decoration decoration : source.decorations()) {
            result = switch (decoration) {
                case OBFUSCATED -> result.withObfuscated(true);
                case BOLD -> result.withBold(true);
                case STRIKETHROUGH -> result.withStrikethrough(true);
                case UNDERLINE -> result.withUnderline(true);
                case ITALIC -> result.withItalic(true);
            };
        }
        return result;
    }
}
