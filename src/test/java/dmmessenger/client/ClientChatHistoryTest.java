package dmmessenger.client;

import net.minecraft.SharedConstants;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.GuiMessageTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientChatHistoryTest {
    private final ClientChatHistory history = new ClientChatHistory();

    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void mergesSharedNoticesWithOnlySelectedTabInArrivalOrder() {
        history.setTabs(Set.of("general", "admin"));
        history.addNativeMessage(line("joined"));
        history.addTabMessage("general", line("general one"));
        history.addTabMessage("admin", line("admin one"));
        history.addNativeMessage(line("command result"));
        history.addTabMessage("general", line("general two"));

        assertEquals(List.of("general two", "command result", "general one", "joined"), contents("general"));
        assertEquals(List.of("command result", "admin one", "joined"), contents("admin"));
        assertEquals(List.of("general two", "command result", "general one", "joined"), contents("general"));
    }

    @Test
    void preservesNativeClickHoverAndInsertionAcrossTabRefreshes() {
        history.setTabs(Set.of("general", "admin"));
        var link = new ClickEvent(ClickEvent.Action.OPEN_URL, "https://example.test/editor");
        var hover = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Open editor"));
        var notice = new GuiMessage(17, Component.literal("Editor: ").append(Component.literal("open").withStyle(style -> style
                .withClickEvent(link).withHoverEvent(hover).withInsertion("editor").withUnderlined(true))),
                null, GuiMessageTag.system());
        history.addNativeMessage(notice);
        history.addTabMessage("general", line("tab message"));

        for (String tab : List.of("general", "admin", "general")) {
            var displayed = history.visibleLines(tab, text -> Component.empty().append("Translated: ").append(text));
            assertSame(notice, displayed.get(displayed.size() - 1));
            if (tab.equals("general")) {
                assertEquals("Translated: tab message", displayed.get(0).content().getString());
            }
            var style = displayed.get(displayed.size() - 1).content().getSiblings().get(0).getStyle();
            assertEquals(link, style.getClickEvent());
            assertEquals(hover, style.getHoverEvent());
            assertEquals("editor", style.getInsertion());
            assertTrue(style.isUnderlined());
        }
    }

    @Test
    void limitsEachHistoryAndDisplaysTheNewestHundredCombinedLines() {
        history.setTabs(Set.of("general", "admin"));
        for (int i = 0; i <= 100; i++) {
            history.addNativeMessage(line("notice " + i));
            history.addTabMessage("general", line("general " + i));
        }

        var general = contents("general");
        assertEquals(100, general.size());
        assertEquals("general 100", general.get(0));
        assertEquals("notice 100", general.get(1));
        assertEquals("notice 51", general.get(general.size() - 1));
        var admin = contents("admin");
        assertEquals(100, admin.size());
        assertEquals("notice 100", admin.get(0));
        assertEquals("notice 1", admin.get(admin.size() - 1));

        for (int i = 101; i <= 200; i++) history.addTabMessage("general", line("general " + i));
        assertEquals("general 101", contents("general").get(contents("general").size() - 1));
        assertEquals(admin, contents("admin"));
    }

    @Test
    void prunesRemovedTabsAndClearsSharedHistoryOnReset() {
        history.setTabs(Set.of("general", "admin"));
        history.addNativeMessage(line("shared"));
        history.addTabMessage("general", line("general one"));
        history.addTabMessage("admin", line("admin one"));
        history.setTabs(Set.of("general"));
        assertFalse(history.addTabMessage("admin", line("late message")));
        history.setTabs(Set.of("general", "admin"));

        assertEquals(List.of("shared"), contents("admin"));
        assertEquals(List.of("general one", "shared"), contents("general"));
        history.clear();
        assertTrue(contents("admin").isEmpty());
        assertTrue(contents("general").isEmpty());
        assertTrue(history.addTabMessage("general", line("before new tab sync")));
        history.setTabs(Set.of("general"));
        assertEquals(List.of("before new tab sync"), contents("general"));
    }

    private List<String> contents(String tab) {
        return history.visibleLines(tab, UnaryOperator.identity()).stream()
                .map(line -> line.content().getString()).toList();
    }

    private static GuiMessage line(String message) {
        return new GuiMessage(42, Component.literal(message), null, GuiMessageTag.system());
    }
}
