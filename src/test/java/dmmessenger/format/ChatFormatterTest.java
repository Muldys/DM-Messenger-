package dmmessenger.format;

import org.junit.jupiter.api.Test;
import dmmessenger.chat.ChatRouter;
import dmmessenger.groups.GroupAppearance;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatFormatterTest {
    @Test
    void structuredVoiceUsesChannelTemplateAndKeepsPlaybackClick() {
        ChatFormatter.Context context = new ChatFormatter.Context(
                "Legend", "RealSteve", "uuid-1", "&6[VIP] ", "", "world", "local", "", "",
                true, true, true, true);
        Component voice = Component.translatableWithFallback("dmmessenger.voice.play", "[▶ Голосовое %s]", "0:01")
                .withStyle(style -> style.withColor(0x75B7FF).withClickEvent(
                        new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,  "__dm_voice:123")));
        Component result = new ChatFormatter().format("&7[&aL&7] {prefix}{player}&7 » {message}", context, null, voice);
        assertEquals("[L] [VIP] Legend » [▶ Голосовое 0:01]", result.getString());
        assertTrue(hasSuggestClick(result, "Legend", "/msg RealSteve "));
        assertTrue(hasSuggestClick(result, "[▶ Голосовое 0:01]", "__dm_voice:123"));
        assertEquals(0x75B7FF, result.getSiblings().get(result.getSiblings().size() - 1).getStyle().getColor().getValue());
    }


    @Test
    void localRangeChecksXzIndependentlyWithoutHypotenuse() {
        assertTrue(ChatRouter.inLocalRange(0, 0, 99, 99, 100));
        assertTrue(ChatRouter.inLocalRange(0, 0, 100, 100, 100));
        assertFalse(ChatRouter.inLocalRange(0, 0, 101, 0, 100));
        assertFalse(ChatRouter.inLocalRange(0, 0, 0, -101, 100));
    }

    @Test
    void legacyCodesStrippedOnlyWhenPermitted() {
        Component plain = ChatFormatter.parseLegacy("&aHello &lWorld", false, false, false);
        assertEquals("&aHello &lWorld", plain.getString());

        Component colored = ChatFormatter.parseLegacy("&aHello &lWorld", true, false, true);
        assertEquals("Hello World", colored.getString());
    }

    @Test
    void hexCodesParsedWhenAllowed() {
        Component noHex = ChatFormatter.parseLegacy("&#FF00AAHi", false, false, false);
        assertEquals("&#FF00AAHi", noHex.getString());

        Component withHex = ChatFormatter.parseLegacy("&#FF00AAHi", false, true, false);
        assertEquals("Hi", withHex.getString());
        assertEquals(0xFF00AA, withHex.getSiblings().get(0).getStyle().getColor().getValue());
    }

    @Test
    void solidColorWithResetLeavesAdjacentTextUncolored() {
        Component colored = ChatFormatter.parseLegacy("A&#FF00AA😀я&rB", true, true, true, true);
        assertEquals("A😀яB", colored.getString());
        List<Component> parts = colored.getSiblings();
        assertNull(parts.get(0).getStyle().getColor());
        assertEquals("😀я", parts.get(1).getString());
        assertEquals(0xFF00AA, parts.get(1).getStyle().getColor().getValue());
        assertNull(parts.get(parts.size() - 1).getStyle().getColor());
    }

    @Test
    void formatIsolatesUserMessageAndAddsClickSuggestOnPlayer() {
        ChatFormatter formatter = new ChatFormatter();
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                "Steve", "uuid-1", "&7[VIP] ", "", "minecraft:overworld",
                "local", "", "{player} &cfake", false, false, false
        );
        Component result = formatter.format("&7[&aL&7] {prefix}{player}{suffix}&7 » &f{message}", ctx);
        String full = result.getString();
        assertTrue(full.contains("[VIP] Steve"));
        assertTrue(full.contains("{player} &cfake"));

        boolean hasClick = hasSuggestClick(result, "Steve", "/msg Steve ");
        assertNotNull(result);
        assertTrue(hasClick);
    }

    @Test
    void gradientParsedOnlyWhenAllowed() {
        Component plain = ChatFormatter.parseLegacy("<gradient:#FF0000:#0000FF>Hi</gradient>", true, true, true, false);
        assertEquals("<gradient:#FF0000:#0000FF>Hi</gradient>", plain.getString());

        Component grad = ChatFormatter.parseLegacy("<gradient:#FF0000:#0000FF>Hi</gradient>", false, false, false, true);
        assertEquals("Hi", grad.getString());
        assertEquals(2, grad.getSiblings().size());
        assertEquals(0xFF0000, grad.getSiblings().get(0).getStyle().getColor().getValue());
        assertEquals(0x0000FF, grad.getSiblings().get(1).getStyle().getColor().getValue());
    }

    @Test
    void gradientBodyParsesLegacyStylesOnlyWhenAllowed() {
        String input = "<gradient:#FF0000:#0000FF>&lд😀&rя</gradient>!";
        Component styled = ChatFormatter.parseLegacy(input, false, false, true, true);
        assertEquals("д😀я!", styled.getString());
        List<Component> parts = styled.getSiblings();
        assertTrue(parts.get(0).getStyle().isBold());
        assertTrue(parts.get(1).getStyle().isBold());
        assertEquals(0x800080, parts.get(1).getStyle().getColor().getValue());
        assertFalse(parts.get(2).getStyle().isBold());
        assertFalse(parts.get(3).getStyle().isBold());

        Component noStyle = ChatFormatter.parseLegacy(input, false, false, false, true);
        assertEquals("&lд😀&rя!", noStyle.getString());
        assertTrue(noStyle.getSiblings().stream().noneMatch(part -> part.getStyle().isBold()));
    }

    @Test
    void gradientPermissionDoesNotEnableLegacyColorsInsideGradient() {
        String input = "<gradient:#FF0000:#0000FF>&aA&#FF00AAB</gradient>";
        Component gradient = ChatFormatter.parseLegacy(input, false, false, true, true);
        assertEquals("&aA&#FF00AAB", gradient.getString());
    }

    @Test
    void gradientColorsWholeUnicodeCodePointsAndLeavesAdjacentTextUncolored() {
        Component gradient = ChatFormatter.parseLegacy("A<gradient:#FF0000:#0000FF>д😀я</gradient>B", true, true, true, true);
        assertEquals("Aд😀яB", gradient.getString());
        List<Component> parts = gradient.getSiblings();
        assertEquals(5, parts.size());
        assertNull(parts.get(0).getStyle().getColor());
        assertEquals(0xFF0000, parts.get(1).getStyle().getColor().getValue());
        assertEquals("😀", parts.get(2).getString());
        assertEquals(0x800080, parts.get(2).getStyle().getColor().getValue());
        assertEquals(0x0000FF, parts.get(3).getStyle().getColor().getValue());
        assertNull(parts.get(parts.size() - 1).getStyle().getColor());
    }

    @Test
    void formattedChannelIsLiteralContentWithScopedColor() {
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                "Steve", "uuid-1", "", "", "", "", "", "hi", false, false, false
        );
        Component name = GroupAppearance.renderName("<red>{player}</red>", GroupAppearance.DEFAULT_COLOR);
        Component line = new ChatFormatter().format("&7[{channel}] {player} {message}", ctx, name);
        assertEquals("[{player}] Steve hi", line.getString());
        var colors = new ArrayList<Integer>();
        line.visit((style, part) -> {
            if (part.equals("{player}") || part.equals("] ")) {
                colors.add(style.getColor().getValue());
            }
            return Optional.empty();
        }, Style.EMPTY);
        assertEquals(List.of(0xFF5555, 0xAAAAAA), colors);
    }

    @Test
    void privateMessageLinesUseLiteralSelfLabel() {
        Component outgoing = ChatRouter.buildPrivateLine(true, "Player2", Component.literal("привет"));
        assertEquals("[я > Player2] привет", outgoing.getString());

        Component incoming = ChatRouter.buildPrivateLine(false, "Player1", Component.literal("привет"));
        assertEquals("[Player1 > я] привет", incoming.getString());
    }

    @Test
    void customNicknameDisplaysColorButKeepsRealClickTarget() {
        ChatFormatter formatter = new ChatFormatter();
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                "&bLegend", "RealSteve", "uuid-1", "", "", "minecraft:overworld",
                "local", "", "hi", false, false, false, false
        );
        Component result = formatter.format("[L] {player} » {message}", ctx);
        assertEquals("[L] Legend » hi", result.getString());
        assertTrue(hasSuggestClick(result, "Legend", "/msg RealSteve "));
    }

    private static boolean hasSuggestClick(Component text, String label, String command) {
        if (text.getString().equals(label)
                && text.getStyle().getClickEvent() != null
                && text.getStyle().getClickEvent().getAction() == ClickEvent.Action.SUGGEST_COMMAND
                && text.getStyle().getClickEvent().getValue().equals(command)) {
            return true;
        }
        for (Component sibling : text.getSiblings()) {
            if (hasSuggestClick(sibling, label, command)) return true;
        }
        return false;
    }
}
