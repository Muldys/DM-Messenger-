package dmmessenger.paper;

import dmmessenger.format.ChatTemplate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PaperPlaceholdersTest {
    @Test void onlyTemplateTokensReachTheExpansion() {
        List<String> tokens = new ArrayList<>();
        var placeholders = new PaperPlaceholders(Logger.getAnonymousLogger(), () -> true, (player, token) -> {
            tokens.add(token);
            return token.equals("%server_online%") ? "&a12" : token;
        });
        var context = new ChatTemplate.Context("%nick_value%", "Steve", "uuid", "%prefix_value%", "%suffix_value%",
                null, null, null, null, true, true, true, true);

        Component rendered = PaperText.format(placeholders.expand(null,
                        "[%server_online%] %unknown_value% {prefix}{player}{suffix} {channel} {message}"),
                context, Component.text("%group_value%"), Component.text("%body_value%"));

        assertEquals(List.of("%server_online%", "%unknown_value%"), tokens);
        assertEquals("[12] %unknown_value% %prefix_value%%nick_value%%suffix_value% %group_value% %body_value%",
                visible(rendered));
    }

    @Test void expansionValuesAndAdjacentTemplateTextCannotFormBuiltInPlaceholders() {
        Map<String, String> values = Map.of("%test_body%", "{message}", "%test_player%", "{player}",
                "%test_brace%", "{", "%test_name%", "player", "%test_empty%", "",
                "%test_markup%", "<click:suggest_command:/help>link</click>");
        var placeholders = new PaperPlaceholders(Logger.getAnonymousLogger(), () -> true,
                (player, token) -> values.getOrDefault(token, token));
        var context = new ChatTemplate.Context("Steve", "Steve", null, null, null, null, null, null,
                null, true, true, true, true);

        Component rendered = PaperText.format(placeholders.expand(null,
                        "%test_body% %test_player% %test_brace%message} {%test_name%} {play%test_empty%er} "
                                + "%test_markup% {player} {message}"),
                context, null, Component.text("chat body"));

        assertEquals("{message} {player} {message} {player} {player} "
                        + "<click:suggest_command:/help>link</click> Steve chat body",
                visible(rendered));
        assertEquals(1, countClickEvents(rendered));
    }

    @Test void unavailableExpansionLeavesTokensIntactAndFailuresLogOnlyOnce() {
        var calls = new AtomicInteger();
        var logger = Logger.getAnonymousLogger();
        var warnings = new AtomicInteger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { warnings.incrementAndGet(); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        var disabled = new PaperPlaceholders(logger, () -> false, (player, token) -> {
            calls.incrementAndGet();
            return "unexpected";
        });
        assertEquals("%test_value% {message}", disabled.expand(null, "%test_value% {message}"));
        assertEquals(0, calls.get());

        var failing = new PaperPlaceholders(logger, () -> true, (player, token) -> {
            if (token.equals("%test_linkage%")) throw new NoClassDefFoundError("test expansion dependency");
            if (token.equals("%test_error%")) throw new IllegalStateException("test expansion failure");
            return "ok";
        });
        assertEquals("%test_linkage% %test_error% ok",
                failing.expand(null, "%test_linkage% %test_error% %test_good%").replace("\u2060", ""));
        assertEquals("%test_error%", failing.expand(null, "%test_error%"));
        assertEquals(1, warnings.get());
    }

    @Test void limitsExpansionCallsAndKeepsOversizedResultsAsTokens() {
        var calls = new AtomicInteger();
        var placeholders = new PaperPlaceholders(Logger.getAnonymousLogger(), () -> true, (player, token) -> {
            calls.incrementAndGet();
            return switch (token) {
                case "%test_huge%" -> "a".repeat(8193);
                case "%test_wide%" -> "a".repeat(64);
                default -> "ok";
            };
        });
        String expanded = placeholders.expand(null, "%test_huge%" + "%test_value%".repeat(36));
        assertEquals(32, calls.get());
        assertEquals("%test_huge%" + "ok".repeat(31) + "%test_value%".repeat(5), expanded.replace("\u2060", ""));

        String nearLimit = "a".repeat(8180) + "%test_wide%";
        assertEquals(nearLimit, placeholders.expand(null, nearLimit));
        assertEquals(33, calls.get());
        String oversized = "a".repeat(8181) + "%test_value%";
        assertEquals(oversized, placeholders.expand(null, oversized));
        assertEquals(33, calls.get());
    }

    private static String visible(Component component) {
        return PlainTextComponentSerializer.plainText().serialize(component).replace("\u2060", "");
    }

    private static int countClickEvents(Component component) {
        return (component.clickEvent() == null ? 0 : 1)
                + component.children().stream().mapToInt(PaperPlaceholdersTest::countClickEvents).sum();
    }
}
