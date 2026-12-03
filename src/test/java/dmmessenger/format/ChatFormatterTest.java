package dmmessenger.format;

import net.minecraft.text.ClickEvent;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import org.junit.jupiter.api.Test;
import dmmessenger.chat.ChatRouter;
import dmmessenger.groups.GroupAppearance;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
        Text voice = Text.translatableWithFallback("dmmessenger.voice.play", "[▶ Голосовое %s]", "0:01")
                .styled(style -> style.withColor(0x75B7FF).withClickEvent(
                        new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:123")));
        Text result = new ChatFormatter().format("&7[&aL&7] {prefix}{player}&7 » {message}", context, null, voice);
        assertEquals("[L] [VIP] Legend » [▶ Голосовое 0:01]", result.getString());
        assertTrue(hasSuggestClick(result, "Legend", "/msg RealSteve "));
        assertTrue(hasSuggestClick(result, "[▶ Голосовое 0:01]", "__dm_voice:123"));
        assertEquals(0x75B7FF, result.getSiblings().getLast().getStyle().getColor().getRgb());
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
        Text plain = ChatFormatter.parseLegacy("&aHello &lWorld", false, false, false);
        assertEquals("&aHello &lWorld", plain.getString());

        Text colored = ChatFormatter.parseLegacy("&aHello &lWorld", true, false, true);
        assertEquals("Hello World", colored.getString());
    }

    @Test
    void hexCodesParsedWhenAllowed() {
        Text noHex = ChatFormatter.parseLegacy("&#FF00AAHi", false, false, false);
        assertEquals("&#FF00AAHi", noHex.getString());

        Text withHex = ChatFormatter.parseLegacy("&#FF00AAHi", false, true, false);
        assertEquals("Hi", withHex.getString());
        assertEquals(0xFF00AA, withHex.getSiblings().getFirst().getStyle().getColor().getRgb());
    }

    @Test
    void solidColorWithResetLeavesAdjacentTextUncolored() {
        Text colored = ChatFormatter.parseLegacy("A&#FF00AA😀я&rB", true, true, true, true);
        assertEquals("A😀яB", colored.getString());
        List<Text> parts = colored.getSiblings();
        assertNull(parts.getFirst().getStyle().getColor());
        assertEquals("😀я", parts.get(1).getString());
        assertEquals(0xFF00AA, parts.get(1).getStyle().getColor().getRgb());
        assertNull(parts.getLast().getStyle().getColor());
    }

    @Test
    void formatIsolatesUserMessageAndAddsClickSuggestOnPlayer() {
        ChatFormatter formatter = new ChatFormatter();
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                "Steve", "uuid-1", "&7[VIP] ", "", "minecraft:overworld",
                "local", "", "{player} &cfake", false, false, false
        );
        Text result = formatter.format("&7[&aL&7] {prefix}{player}{suffix}&7 » &f{message}", ctx);
        String full = result.getString();
        assertTrue(full.contains("[VIP] Steve"));
        assertTrue(full.contains("{player} &cfake"));

        boolean hasClick = hasSuggestClick(result, "Steve", "/msg Steve ");
        assertNotNull(result);
        assertTrue(hasClick);
    }

    @Test
    void gradientParsedOnlyWhenAllowed() {
        Text plain = ChatFormatter.parseLegacy("<gradient:#FF0000:#0000FF>Hi</gradient>", true, true, true, false);
        assertEquals("<gradient:#FF0000:#0000FF>Hi</gradient>", plain.getString());

        Text grad = ChatFormatter.parseLegacy("<gradient:#FF0000:#0000FF>Hi</gradient>", false, false, false, true);
        assertEquals("Hi", grad.getString());
        assertEquals(2, grad.getSiblings().size());
        assertEquals(0xFF0000, grad.getSiblings().get(0).getStyle().getColor().getRgb());
        assertEquals(0x0000FF, grad.getSiblings().get(1).getStyle().getColor().getRgb());
    }

    @Test
    void gradientBodyParsesLegacyStylesOnlyWhenAllowed() {
        String input = "<gradient:#FF0000:#0000FF>&lд😀&rя</gradient>!";
        Text styled = ChatFormatter.parseLegacy(input, false, false, true, true);
        assertEquals("д😀я!", styled.getString());
        List<Text> parts = styled.getSiblings();
        assertTrue(parts.get(0).getStyle().isBold());
        assertTrue(parts.get(1).getStyle().isBold());
        assertEquals(0x800080, parts.get(1).getStyle().getColor().getRgb());
        assertFalse(parts.get(2).getStyle().isBold());
        assertFalse(parts.get(3).getStyle().isBold());

        Text noStyle = ChatFormatter.parseLegacy(input, false, false, false, true);
        assertEquals("&lд😀&rя!", noStyle.getString());
        assertTrue(noStyle.getSiblings().stream().noneMatch(part -> part.getStyle().isBold()));
    }

    @Test
    void gradientPermissionDoesNotEnableLegacyColorsInsideGradient() {
        String input = "<gradient:#FF0000:#0000FF>&aA&#FF00AAB</gradient>";
        Text gradient = ChatFormatter.parseLegacy(input, false, false, true, true);
        assertEquals("&aA&#FF00AAB", gradient.getString());
    }

    @Test
    void gradientColorsWholeUnicodeCodePointsAndLeavesAdjacentTextUncolored() {
        Text gradient = ChatFormatter.parseLegacy("A<gradient:#FF0000:#0000FF>д😀я</gradient>B", true, true, true, true);
        assertEquals("Aд😀яB", gradient.getString());
        List<Text> parts = gradient.getSiblings();
        assertEquals(5, parts.size());
        assertNull(parts.getFirst().getStyle().getColor());
        assertEquals(0xFF0000, parts.get(1).getStyle().getColor().getRgb());
        assertEquals("😀", parts.get(2).getString());
        assertEquals(0x800080, parts.get(2).getStyle().getColor().getRgb());
        assertEquals(0x0000FF, parts.get(3).getStyle().getColor().getRgb());
        assertNull(parts.getLast().getStyle().getColor());
    }

    @Test
    void formattedChannelIsLiteralContentWithScopedColor() {
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                "Steve", "uuid-1", "", "", "", "", "", "hi", false, false, false
        );
        Text name = GroupAppearance.renderName("<red>{player}</red>", GroupAppearance.DEFAULT_COLOR);
        Text line = new ChatFormatter().format("&7[{channel}] {player} {message}", ctx, name);
        assertEquals("[{player}] Steve hi", line.getString());
        var colors = new ArrayList<Integer>();
        line.visit((style, part) -> {
            if (part.equals("{player}") || part.equals("] ")) {
                colors.add(style.getColor().getRgb());
            }
            return Optional.empty();
        }, Style.EMPTY);
        assertEquals(List.of(0xFF5555, 0xAAAAAA), colors);
    }

    @Test
    void privateMessageLinesUseLiteralSelfLabel() {
        Text outgoing = ChatRouter.buildPrivateLine(true, "Player2", Text.literal("привет"));
        assertEquals("[я > Player2] привет", outgoing.getString());

        Text incoming = ChatRouter.buildPrivateLine(false, "Player1", Text.literal("привет"));
        assertEquals("[Player1 > я] привет", incoming.getString());
    }

    @Test
    void customNicknameDisplaysColorButKeepsRealClickTarget() {
        ChatFormatter formatter = new ChatFormatter();
        ChatFormatter.Context ctx = new ChatFormatter.Context(
                "&bLegend", "RealSteve", "uuid-1", "", "", "minecraft:overworld",
                "local", "", "hi", false, false, false, false
        );
        Text result = formatter.format("[L] {player} » {message}", ctx);
        assertEquals("[L] Legend » hi", result.getString());
        assertTrue(hasSuggestClick(result, "Legend", "/msg RealSteve "));
    }

    private static boolean hasSuggestClick(Text text, String label, String command) {
        if (text.getString().equals(label)
                && text.getStyle().getClickEvent() != null
                && text.getStyle().getClickEvent().getAction() == ClickEvent.Action.SUGGEST_COMMAND
                && text.getStyle().getClickEvent().getValue().equals(command)) {
            return true;
        }
        for (Text sibling : text.getSiblings()) {
            if (hasSuggestClick(sibling, label, command)) return true;
        }
        return false;
    }
}
