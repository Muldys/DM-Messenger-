package dmmessenger.paper;

import dmmessenger.format.ChatTemplate;
import dmmessenger.format.NoticeText;
import dmmessenger.format.StyledText;
import dmmessenger.format.TextFormatter;
import dmmessenger.format.TextStyle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import java.time.Clock;

/** Adventure rendering only; parsing and template rules belong to the shared core. */
public final class PaperText {
    private PaperText() { }

    public static Component parse(String input) {
        return render(TextFormatter.parseLegacy(input, true, true, true, true));
    }

    static Component notice(String input) {
        return render(NoticeText.parse(input));
    }

    static Component reportNotification(String input) {
        return render(NoticeText.parseReportNotification(input));
    }

    static Component translatableNotice(String key, String fallback) {
        Component prefix = Component.text(NoticeText.PREFIX, TextColor.color(NoticeText.PREFIX_COLOR));
        return Component.translatable(key, prefix).fallback("%s " + fallback);
    }

    public static Component render(StyledText text) {
        Component result = Component.text(text.literal());
        if (text.style().color() != null) result = result.color(TextColor.color(text.style().color().rgb()));
        for (TextStyle.Decoration decoration : text.style().decorations()) {
            result = result.decorate(switch (decoration) {
                case OBFUSCATED -> TextDecoration.OBFUSCATED;
                case BOLD -> TextDecoration.BOLD;
                case STRIKETHROUGH -> TextDecoration.STRIKETHROUGH;
                case UNDERLINE -> TextDecoration.UNDERLINED;
                case ITALIC -> TextDecoration.ITALIC;
            });
        }
        for (StyledText child : text.children()) result = result.append(render(child));
        return result;
    }

    public static Component format(String template, ChatTemplate.Context context, Component channel, Component body) {
        return render(ChatTemplate.format(template, context, channel != null, body != null,
                Clock.systemDefaultZone()), channel, body);
    }

    private static Component render(ChatTemplate.Part part, Component channel, Component body) {
        return switch (part) {
            case ChatTemplate.Group group -> {
                Component result = Component.empty();
                for (ChatTemplate.Part child : group.parts()) result = result.append(render(child, channel, body));
                yield result;
            }
            case ChatTemplate.Styled styled -> render(styled.text());
            case ChatTemplate.Player player -> Component.empty()
                    .clickEvent(ClickEvent.suggestCommand("/msg " + player.clickName() + " "))
                    .append(render(player.text()));
            case ChatTemplate.Display display -> display == ChatTemplate.Display.CHANNEL ? channel : body;
        };
    }

    public static Component privateLine(boolean outgoing, String other, String body) {
        Component name = parse(other).clickEvent(ClickEvent.suggestCommand("/msg " + other + " "));
        return Component.text("[", TextColor.color(0x9AA0B0))
                .append(outgoing ? Component.text("я", TextColor.color(0xE887FF)) : name)
                .append(Component.text(" > "))
                .append(outgoing ? name : Component.text("я", TextColor.color(0xE887FF)))
                .append(Component.text("] ")).append(parse(body).colorIfAbsent(TextColor.color(0xF5F7FA)));
    }
}
