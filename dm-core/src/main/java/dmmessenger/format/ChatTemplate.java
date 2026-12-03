package dmmessenger.format;

import java.time.Clock;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Resolves trusted chat templates while keeping the message and structured displays separate. */
public final class ChatTemplate {
    private static final String MESSAGE = "{message}";
    private static final String CHANNEL = "{channel}";
    private static final String PLAYER = "{player}";
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm");

    private ChatTemplate() {
    }

    public record Context(
            String player, String clickPlayer, String uuid, String prefix, String suffix, String world,
            String channel, String receiver, String message,
            boolean allowColor, boolean allowHex, boolean allowStyle, boolean allowGradient
    ) {
    }

    public sealed interface Part permits Group, Styled, Player, Display {
    }

    public record Group(List<Part> parts) implements Part {
        public Group {
            parts = List.copyOf(parts);
        }
    }

    public record Styled(StyledText text) implements Part {
    }

    public record Player(StyledText text, String clickName) implements Part {
    }

    public enum Display implements Part {
        CHANNEL, MESSAGE
    }

    public static Group format(
            String template, Context ctx, boolean structuredChannel, boolean structuredMessage, Clock clock) {
        String safeTemplate = template != null ? template : MESSAGE;
        int msgIndex = safeTemplate.indexOf(MESSAGE);
        if (msgIndex < 0) {
            return new Group(List.of(formatTemplatePart(safeTemplate, ctx, structuredChannel, clock)));
        }

        List<Part> parts = new ArrayList<>();
        if (msgIndex > 0) {
            parts.add(formatTemplatePart(safeTemplate.substring(0, msgIndex), ctx, structuredChannel, clock));
        }
        if (structuredMessage) {
            parts.add(Display.MESSAGE);
        } else if (ctx.message() != null && !ctx.message().isEmpty()) {
            parts.add(new Styled(TextFormatter.parseLegacy(
                    ctx.message(), ctx.allowColor(), ctx.allowHex(), ctx.allowStyle(), ctx.allowGradient())));
        }
        int afterMessage = msgIndex + MESSAGE.length();
        if (afterMessage < safeTemplate.length()) {
            parts.add(formatTemplatePart(safeTemplate.substring(afterMessage), ctx, structuredChannel, clock));
        }
        return new Group(parts);
    }

    private static Part formatTemplatePart(String part, Context ctx, boolean structuredChannel, Clock clock) {
        if (!structuredChannel) {
            return resolveTemplatePart(part, ctx, TextStyle.EMPTY, true, clock).part();
        }

        List<Part> parts = new ArrayList<>();
        TextStyle carryStyle = TextStyle.EMPTY;
        int cursor = 0;
        int channelIndex;
        while ((channelIndex = part.indexOf(CHANNEL, cursor)) >= 0) {
            Resolved segment = resolveTemplatePart(part.substring(cursor, channelIndex), ctx, carryStyle, false, clock);
            parts.add(segment.part());
            parts.add(Display.CHANNEL);
            carryStyle = segment.endStyle();
            cursor = channelIndex + CHANNEL.length();
        }
        parts.add(resolveTemplatePart(part.substring(cursor), ctx, carryStyle, false, clock).part());
        return new Group(parts);
    }

    private record Resolved(Part part, TextStyle endStyle) {
    }

    private static Resolved resolveTemplatePart(
            String part, Context ctx, TextStyle initialStyle, boolean useLegacyChannel, Clock clock) {
        String time = LocalTime.now(clock).format(TIME_FORMAT);
        Map<String, String> placeholders = Map.of(
                "{uuid}", nullToEmpty(ctx.uuid()),
                "{prefix}", nullToEmpty(ctx.prefix()),
                "{suffix}", nullToEmpty(ctx.suffix()),
                "{world}", nullToEmpty(ctx.world()),
                CHANNEL, useLegacyChannel ? nullToEmpty(ctx.channel()) : CHANNEL,
                "{time}", time,
                "{receiver}", nullToEmpty(ctx.receiver())
        );

        String resolved = part;
        for (var entry : placeholders.entrySet()) {
            resolved = resolved.replace(entry.getKey(), entry.getValue());
        }

        String playerDisplay = nullToEmpty(ctx.player());
        int playerIdx = resolved.indexOf(PLAYER);
        if (playerIdx < 0 || playerDisplay.isEmpty()) {
            String text = resolved.replace(PLAYER, playerDisplay);
            TextFormatter.ParsedResult parsed = TextFormatter.parseLegacyWithStyle(text, initialStyle, true, true, true);
            StyledText styled = text.contains(TextFormatter.GRADIENT_OPEN)
                    ? TextFormatter.parseLegacy(text, true, true, true, true)
                    : parsed.text();
            return new Resolved(new Styled(styled), parsed.endStyle());
        }

        String clickName = nullToEmpty(ctx.clickPlayer()).isEmpty() ? playerDisplay : ctx.clickPlayer();
        List<Part> parts = new ArrayList<>();
        int cursor = 0;
        TextStyle carryStyle = initialStyle;
        while (playerIdx >= 0) {
            String segment = resolved.substring(cursor, playerIdx);
            if (!segment.isEmpty()) {
                TextFormatter.ParsedResult parsed =
                        TextFormatter.parseLegacyWithStyle(segment, carryStyle, true, true, true);
                parts.add(new Styled(parsed.text()));
                carryStyle = parsed.endStyle();
            }
            StyledText parsedName = playerDisplay.contains(TextFormatter.GRADIENT_OPEN)
                    ? TextFormatter.parseLegacy(playerDisplay, true, true, true, true)
                    : TextFormatter.parseLegacyWithStyle(playerDisplay, carryStyle, true, true, true).text();
            parts.add(new Player(parsedName, clickName));
            cursor = playerIdx + PLAYER.length();
            playerIdx = resolved.indexOf(PLAYER, cursor);
        }
        if (cursor < resolved.length()) {
            TextFormatter.ParsedResult parsed =
                    TextFormatter.parseLegacyWithStyle(resolved.substring(cursor), carryStyle, true, true, true);
            parts.add(new Styled(parsed.text()));
            carryStyle = parsed.endStyle();
        }
        return new Resolved(new Group(parts), carryStyle);
    }

    private static String nullToEmpty(String value) {
        return value != null ? value : "";
    }
}
