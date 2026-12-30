package dmmessenger.paper;

import dmmessenger.format.ChatTemplate;
import dmmessenger.creators.CreatorProfile;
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
        return format(template, context, channel, body, null);
    }

    public static Component format(String template, ChatTemplate.Context context, Component channel, Component body, CreatorProfile profile) {
        return render(ChatTemplate.format(template, context, channel != null, body != null,
                Clock.systemDefaultZone()), channel, body, profile);
    }

    private static Component render(ChatTemplate.Part part, Component channel, Component body, CreatorProfile profile) {
        if (part instanceof ChatTemplate.Group group) {
                Component result = Component.empty();
                for (ChatTemplate.Part child : group.parts()) result = result.append(render(child, channel, body, profile));
                return result;
            }
        if (part instanceof ChatTemplate.Styled styled) return render(styled.text());
        if (part instanceof ChatTemplate.PrefixPart prefix) return Component.empty()
                    .clickEvent(ClickEvent.suggestCommand("/msg " + prefix.clickName() + " "))
                    .append(render(prefix.text()));
        if (part instanceof ChatTemplate.Player player) return Component.empty()
                    .clickEvent(ClickEvent.suggestCommand("/msg " + player.clickName() + " "))
                    .append(render(player.text())).append(liveBadge(profile));
        if (part instanceof ChatTemplate.Display display) return display == ChatTemplate.Display.CHANNEL ? channel : body;
        throw new IllegalArgumentException("Unknown template part: " + part);
    }

    static Component liveBadge(CreatorProfile profile) {
        if (profile == null) return Component.empty();
        boolean youtube = profile.youtubeLive() && !profile.youtubeUrl().isBlank();
        boolean twitch = profile.twitchLive() && !profile.twitchUrl().isBlank();
        if (!youtube && !twitch) return Component.empty();
        return Component.text(" ● LIVE", TextColor.color(youtube && twitch ? 0x2F80ED : youtube ? 0xFF3B30 : 0x9146FF));
    }

    public static Component privateLine(boolean outgoing, String other, String body) {
        return privateLine(outgoing, other, body, null);
    }

    public static Component privateLine(boolean outgoing, String other, String body, CreatorProfile profile) {
        Component name = parse(other).append(liveBadge(profile))
                .clickEvent(ClickEvent.suggestCommand("/msg " + other + " "));
        return Component.text("[", TextColor.color(0x9AA0B0))
                .append(outgoing ? Component.text("я", TextColor.color(0xE887FF)) : name)
                .append(Component.text(" > "))
                .append(outgoing ? name : Component.text("я", TextColor.color(0xE887FF)))
                .append(Component.text("] ")).append(parse(body).colorIfAbsent(TextColor.color(0xF5F7FA)));
    }
}
