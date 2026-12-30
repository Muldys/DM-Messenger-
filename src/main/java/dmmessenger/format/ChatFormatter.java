package dmmessenger.format;

import net.minecraft.network.chat.ClickEvent;
import java.time.Clock;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;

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

    public Component format(String template, Context ctx) {
        return format(template, ctx, null);
    }

    public Component format(String template, Context ctx, Component channelDisplay) {
        return format(template, ctx, channelDisplay, null);
    }

    /** Keeps structured message content, including voice playback clicks, inside the channel template. */
    public Component format(String template, Context ctx, Component channelDisplay, Component messageDisplay) {
        return format(template, ctx, channelDisplay, messageDisplay, null);
    }

    public Component format(String template, Context ctx, Component channelDisplay, Component messageDisplay,
                            dmmessenger.creators.CreatorProfile profile) {
        ChatTemplate.Context context = ctx == null ? null : new ChatTemplate.Context(
                ctx.player(), ctx.clickPlayer(), ctx.uuid(), ctx.prefix(), ctx.suffix(), ctx.world(),
                ctx.channel(), ctx.receiver(), ctx.message(),
                ctx.allowColor(), ctx.allowHex(), ctx.allowStyle(), ctx.allowGradient());
        ChatTemplate.Part result = ChatTemplate.format(
                template, context, channelDisplay != null, messageDisplay != null, Clock.systemDefaultZone());
        return renderTemplate(result, channelDisplay, messageDisplay, profile);
    }

    private static Component renderTemplate(ChatTemplate.Part part, Component channelDisplay, Component messageDisplay,
                                            dmmessenger.creators.CreatorProfile profile) {
        if (part instanceof ChatTemplate.Group group) {
            MutableComponent result = Component.empty();
            for (ChatTemplate.Part child : group.parts()) {
                result.append(renderTemplate(child, channelDisplay, messageDisplay, profile));
            }
            return result;
        }
        if (part instanceof ChatTemplate.Styled styled) return render(styled.text());
        if (part instanceof ChatTemplate.Player player) return Component.empty()
                .setStyle(Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                        "/msg " + player.clickName() + " ")))
                .append(render(player.text()))
                .append(CreatorBadge.color(profile) == 0 ? Component.empty()
                        : Component.literal(CreatorBadge.TEXT).withStyle(style -> style.withColor(CreatorBadge.color(profile))));
        if (part instanceof ChatTemplate.PrefixPart prefix) return Component.empty()
                .setStyle(Style.EMPTY.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                        "/msg " + prefix.clickName() + " ")))
                .append(render(prefix.text()));
        if (part instanceof ChatTemplate.Display display) return switch (display) {
            case CHANNEL -> channelDisplay.copy();
            case MESSAGE -> messageDisplay;
        };
        throw new IllegalArgumentException("Unknown chat part: " + part);
    }

    public static MutableComponent parseLegacy(String input, boolean allowColor, boolean allowHex, boolean allowStyle) {
        return parseLegacy(input, allowColor, allowHex, allowStyle, allowHex);
    }

    public static MutableComponent parseLegacy(
            String input, boolean allowColor, boolean allowHex, boolean allowStyle, boolean allowGradient) {
        return render(TextFormatter.parseLegacy(input, allowColor, allowHex, allowStyle, allowGradient));
    }

    public static MutableComponent parseDecoratedName(String input) {
        return render(TextFormatter.parseDecoratedName(input));
    }

    public static MutableComponent notice(String input) {
        return render(NoticeText.parse(input));
    }

    public static MutableComponent reportNotification(String input) {
        return render(NoticeText.parseReportNotification(input));
    }

    public static MutableComponent translatableNotice(String key, String fallback) {
        Component prefix = Component.literal(NoticeText.PREFIX).withStyle(style -> style.withColor(NoticeText.PREFIX_COLOR));
        return Component.translatableWithFallback(key, "%s " + fallback, prefix);
    }

    public static Integer parseRgb(String value) {
        return TextFormatter.parseRgb(value);
    }

    private static MutableComponent render(StyledText text) {
        MutableComponent result = Component.literal(text.literal()).setStyle(renderStyle(text.style()));
        for (StyledText child : text.children()) {
            result.append(render(child));
        }
        return result;
    }

    private static Style renderStyle(TextStyle source) {
        Style result = Style.EMPTY;
        TextStyle.Color color = source.color();
        if (color != null) {
            result = result.withColor(color.rgb());
        }
        for (TextStyle.Decoration decoration : source.decorations()) {
            result = switch (decoration) {
                case OBFUSCATED -> result.withObfuscated(true);
                case BOLD -> result.withBold(true);
                case STRIKETHROUGH -> result.withStrikethrough(true);
                case UNDERLINE -> result.withUnderlined(true);
                case ITALIC -> result.withItalic(true);
            };
        }
        return result;
    }
}
