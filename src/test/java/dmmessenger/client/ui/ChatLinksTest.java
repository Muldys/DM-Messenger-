package dmmessenger.client.ui;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;

class ChatLinksTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
    private record Fragment(Style style, String text) { }
    private static List<Fragment> fragments(Component text) {
        List<Fragment> result = new ArrayList<>();
        text.visit((style, value) -> { if (!value.isEmpty()) result.add(new Fragment(style, value)); return Optional.empty(); }, Style.EMPTY);
        return result;
    }

    @Test void plainEditorUrlGetsVanillaActionWithoutChangingTextOrColor() {
        String url = "https://luckperms.net/editor/test-session";
        Component original = Component.literal("[LP] Open editor:\n").append(Component.literal(url).withStyle(style -> style.withColor(0x55ffff)));
        Component result = ChatLinks.linkify(original);
        assertEquals(original.getString(), result.getString());
        var link = fragments(result).stream().filter(part -> part.text.equals(url)).findFirst().orElseThrow();
        assertEquals(new ClickEvent(ClickEvent.Action.OPEN_URL, url), link.style.getClickEvent());
        assertEquals(url, link.style.getInsertion());
        assertEquals(0x55ffff, link.style.getColor().getValue());
        assertTrue(link.style.isUnderlined());
        assertEquals(result, ChatLinks.linkify(result));
    }

    @Test void linkSpansFormattingFragmentsAndKeepsExistingHover() {
        var hover = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("tooltip"));
        Component original = Component.literal("https://luck").withStyle(style -> style.withColor(0xaa00ff).withHoverEvent(hover))
                .append(Component.literal("perms.net/editor/test").withStyle(style -> style.withColor(0xff00ff)));
        List<Fragment> result = fragments(ChatLinks.linkify(original));
        assertEquals(2, result.size());
        for (Fragment fragment : result) assertEquals(new ClickEvent(ClickEvent.Action.OPEN_URL, "https://luckperms.net/editor/test"), fragment.style.getClickEvent());
        assertEquals(0xaa00ff, result.get(0).style.getColor().getValue());
        assertEquals(0xff00ff, result.get(result.size() - 1).style.getColor().getValue());
        assertEquals(hover, result.get(0).style.getHoverEvent());
    }

    @Test void preservesInheritedCommandActionsAndInsertion() {
        var command = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/msg ItsDisa ");
        Component original = Component.empty().withStyle(style -> style.withClickEvent(command).withInsertion("keep"))
                .append(Component.literal("https://example.com"));
        for (Fragment fragment : fragments(ChatLinks.linkify(original))) {
            assertEquals(command, fragment.style.getClickEvent());
            assertEquals("keep", fragment.style.getInsertion());
        }
    }

    @Test void acceptsOnlyValidHttpUrlsAndTrimsOutsidePunctuation() {
        Component text = ChatLinks.linkify(Component.literal("(https://example.com/a_(b)). HTTP://example.org! javascript:alert(1) file:///tmp/x https://?bad"));
        List<String> urls = fragments(text).stream().map(part -> part.style.getClickEvent()).filter(java.util.Objects::nonNull)
                .map(event -> event.getValue()).toList();
        assertEquals(List.of("https://example.com/a_(b)", "HTTP://example.org"), urls);
        Component noLinks = Component.literal("ordinary text file:///tmp/x javascript:alert(1)");
        assertSame(noLinks, ChatLinks.linkify(noLinks));
    }
}
