package dmmessenger.chat;

import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.*;

class EmojiCatalogTest {
    @Test
    void replacesEveryPickerAliasWithItsGlyph() {
        for (var entry : EmojiCatalog.entries()) {
            assertEquals("before " + entry.glyph() + " after",
                    EmojiCatalog.replaceAliases("before " + entry.alias() + " after"));
        }
        assertEquals("☺ ♥ ★", EmojiCatalog.replaceAliases(":smile: :heart: :star:"));
    }

    @Test
    void keepsUnknownIncompleteAndCaseSensitiveAliases() {
        String text = ":unknown: :SMILE: :smile : :smiley:";
        assertSame(text, EmojiCatalog.replaceAliases(text));
        assertEquals(":unknown:♥:smile", EmojiCatalog.replaceAliases(":unknown::heart::smile"));
    }

    @Test
    void replacesAdjacentAliasesAndPreservesLiteralUnicodeAndFormatting() {
        assertEquals("☺♥★", EmojiCatalog.replaceAliases(":smile::heart::star:"));
        String literal = "Привет ☺ ♥ 😀 &a §b <gradient:#ffffff:#000000>";
        assertSame(literal, EmojiCatalog.replaceAliases(literal));
        assertEquals("😀♥Привет", EmojiCatalog.replaceAliases("😀:heart:Привет"));
        assertEquals("&a♥§b", EmojiCatalog.replaceAliases("&a:heart:§b"));
        assertEquals("", EmojiCatalog.replaceAliases(""));
        assertNull(EmojiCatalog.replaceAliases(null));
    }

    @Test
    void repeatedNormalizationIsStableAndDoesNotExpandInput() {
        String input = "::smile::heart::unknown:".repeat(2_000);
        String normalized = EmojiCatalog.replaceAliases(input);
        assertTrue(normalized.length() < input.length());
        assertEquals(normalized, EmojiCatalog.replaceAliases(normalized));
        String colons = ":".repeat(32_767);
        assertSame(colons, EmojiCatalog.replaceAliases(colons));
    }

    @Test
    void paletteIsImmutableUniqueAndContainsOnlySingleSafeBmpSymbols() {
        assertThrows(UnsupportedOperationException.class, () -> EmojiCatalog.entries().clear());
        var aliases = new HashSet<String>();
        var glyphs = new HashSet<String>();
        for (var entry : EmojiCatalog.entries()) {
            assertTrue(aliases.add(entry.alias()));
            assertTrue(glyphs.add(entry.glyph()));
            assertTrue(entry.alias().matches(":[a-z]+:"));
            assertEquals(1, entry.glyph().length());
            assertFalse(Character.isSurrogate(entry.glyph().charAt(0)));
            assertFalse(Character.isISOControl(entry.glyph().charAt(0)));
            assertFalse(entry.glyph().contains("§"));
            assertFalse(entry.labelRu().isBlank());
            assertFalse(entry.labelEn().isBlank());
        }
    }
}
