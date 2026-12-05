package dmmessenger.client.ui;

import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;

class ChatLinksTest {
    @BeforeAll static void bootstrapMinecraft() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }
    private record Fragment(Style style, String text) { }
    private static List<Fragment> fragments(Text text) {
        List<Fragment> result = new ArrayList<>();
        text.visit((style, value) -> { if (!value.isEmpty()) result.add(new Fragment(style, value)); return Optional.empty(); }, Style.EMPTY);
        return result;
    }

    @Test void plainEditorUrlGetsVanillaActionWithoutChangingTextOrColor() {
        String url = "https://luckperms.net/editor/test-session";
        Text original = Text.literal("[LP] Open editor:\n").append(Text.literal(url).styled(style -> style.withColor(0x55ffff)));
        Text result = ChatLinks.linkify(original);
        assertEquals(original.getString(), result.getString());
        var link = fragments(result).stream().filter(part -> part.text.equals(url)).findFirst().orElseThrow();
        assertEquals(new ClickEvent(ClickEvent.Action.OPEN_URL, url), link.style.getClickEvent());
        assertEquals(url, link.style.getInsertion());
        assertEquals(0x55ffff, link.style.getColor().getRgb());
        assertTrue(link.style.isUnderlined());
        assertEquals(result, ChatLinks.linkify(result));
    }

    @Test void linkSpansFormattingFragmentsAndKeepsExistingHover() {
        var hover = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Text.literal("tooltip"));
        Text original = Text.literal("https://luck").styled(style -> style.withColor(0xaa00ff).withHoverEvent(hover))
                .append(Text.literal("perms.net/editor/test").styled(style -> style.withColor(0xff00ff)));
        List<Fragment> result = fragments(ChatLinks.linkify(original));
        assertEquals(2, result.size());
        for (Fragment fragment : result) assertEquals(new ClickEvent(ClickEvent.Action.OPEN_URL,
                "https://luckperms.net/editor/test"), fragment.style.getClickEvent());
        assertEquals(0xaa00ff, result.getFirst().style.getColor().getRgb());
        assertEquals(0xff00ff, result.getLast().style.getColor().getRgb());
        assertEquals(hover, result.getFirst().style.getHoverEvent());
    }

    @Test void preservesInheritedCommandActionsAndInsertion() {
        var command = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/msg ItsDisa ");
        Text original = Text.empty().styled(style -> style.withClickEvent(command).withInsertion("keep"))
                .append(Text.literal("https://example.com"));
        for (Fragment fragment : fragments(ChatLinks.linkify(original))) {
            assertEquals(command, fragment.style.getClickEvent());
            assertEquals("keep", fragment.style.getInsertion());
        }
    }

    @Test void acceptsOnlyValidHttpUrlsAndTrimsOutsidePunctuation() {
        Text text = ChatLinks.linkify(Text.literal("(https://example.com/a_(b)). HTTP://example.org! javascript:alert(1) file:///tmp/x https://?bad"));
        List<String> urls = fragments(text).stream().map(part -> part.style.getClickEvent()).filter(java.util.Objects::nonNull)
                .map(ClickEvent::getValue).toList();
        assertEquals(List.of("https://example.com/a_(b)", "HTTP://example.org"), urls);
        Text noLinks = Text.literal("ordinary text file:///tmp/x javascript:alert(1)");
        assertSame(noLinks, ChatLinks.linkify(noLinks));
    }
}
