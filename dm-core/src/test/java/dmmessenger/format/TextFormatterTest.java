package dmmessenger.format;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static dmmessenger.format.TextStyle.Decoration.BOLD;
import static dmmessenger.format.TextStyle.Decoration.ITALIC;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class TextFormatterTest {
    @Test
    void legacyPermissionsKeepDisallowedAndInvalidCodesLiteral() {
        String input = "&AH&#12abEFé&l!&r?&#00zz00";
        assertEquals(input, TextFormatter.parseLegacy(input, false, false, false, false).plainText());
        assertEquals("H&#12abEFé&l!?&#00zz00",
                TextFormatter.parseLegacy(input, true, false, false, false).plainText());
        assertEquals("&AHé&l!?&#00zz00",
                TextFormatter.parseLegacy(input, false, true, false, false).plainText());

        StyledText styled = TextFormatter.parseLegacy(input, true, true, true, false);
        assertEquals("Hé!?&#00zz00", styled.plainText());
        List<TextStyle> styles = styles(styled);
        assertEquals("green", styles.get(0).color().legacyName());
        assertEquals(0x12ABEF, styles.get(1).color().rgb());
        assertNull(styles.get(1).color().legacyName());
        assertEquals(Set.of(BOLD), styles.get(2).decorations());
        assertEquals(TextStyle.EMPTY, styles.get(3));
    }

    @Test
    void gradientCountsUnicodeCodePointsAndKeepsExplicitColors() {
        String input = "<gradient:#FF0000:#0000FF>&lA&a😀&rZ</gradient>";
        StyledText gradient = TextFormatter.parseLegacy(input, true, false, true, true);
        assertEquals("A😀Z", gradient.plainText());
        assertEquals(List.of("A", "😀", "Z"), gradient.children().stream().map(StyledText::literal).toList());
        assertEquals(List.of(0xFF0000, 0x55FF55, 0x0000FF),
                styles(gradient).stream().map(style -> style.color().rgb()).toList());
        assertEquals(List.of(Set.of(BOLD), Set.of(), Set.of()),
                styles(gradient).stream().map(TextStyle::decorations).toList());

        StyledText rgbOnly = TextFormatter.parseLegacy(
                "<gradient:FF0000:0000FF>A😀Z</gradient>", false, false, false, true);
        assertEquals(0x800080, rgbOnly.children().get(1).style().color().rgb());
        assertEquals(input, TextFormatter.parseLegacy(input, false, false, false, false).plainText());
    }

    @Test
    void groupTagsInheritStylesAndResetOnlyTheirScopes() {
        StyledText name = TextFormatter.parseDecoratedName(
                "<bold>A<italic>B</italic><red>C</red>D<reset>E");
        assertEquals("ABCDE", name.plainText());
        List<TextStyle> styles = styles(name);
        assertEquals(List.of(Set.of(BOLD), Set.of(BOLD, ITALIC), Set.of(BOLD), Set.of(BOLD), Set.of()),
                styles.stream().map(TextStyle::decorations).toList());
        assertEquals(0xFF5555, styles.get(2).color().rgb());
        assertNull(styles.get(3).color());
    }

    @Test
    void unknownTagsAndInvalidOrUnclosedGradientsStayLiteral() {
        String unknown = "<click:run_command:/op @a><hover:show_text:X><resetX>&oops</hover></click>";
        String expected = "<click:run_command:/op @a><hover:show_text:X><resetX>ops</hover></click>";
        assertEquals(expected, TextFormatter.parseDecoratedName(unknown).plainText());
        String[] literals = {
                "<click:run_command:/op &a>",
                "<gradient:#FF0000:#0000FF:extra>A</gradient>",
                "<gradient:#FF0000:#0000FF>A",
                "<RED>A</RED>"
        };
        for (String literal : literals) {
            assertEquals(literal, TextFormatter.parseDecoratedName(literal).plainText());
        }
    }

    private static List<TextStyle> styles(StyledText text) {
        List<TextStyle> styles = new ArrayList<>();
        text.visit((style, part) -> styles.add(style));
        return styles;
    }
}
