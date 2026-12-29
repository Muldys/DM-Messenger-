package dmmessenger.groups;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class GroupNamesTest {
    @Test
    void trimsRawNameAndCountsVisibleUnicodeCodePoints() {
        String decorated = "<gradient:#A00000:#0000B0><bold>12345678901234567890123😀</bold></gradient>";
        assertEquals(decorated, GroupNames.normalizeName("  " + decorated + "  "));
        assertEquals("12345678901234567890123😀", GroupNames.plainName(decorated));
        assertEquals(24, GroupNames.visibleNameLength(decorated));
        assertNull(GroupNames.normalizeName(decorated + "!"));
    }

    @Test
    void checksRawLengthBlankNamesAndVisibleControlCharacters() {
        String atRawLimit = "&a".repeat(255) + "AB";
        assertEquals(GroupNames.MAX_RAW_NAME_LENGTH, atRawLimit.length());
        assertEquals(atRawLimit, GroupNames.normalizeName(atRawLimit));
        assertNull(GroupNames.normalizeName(atRawLimit + "C"));
        assertNull(GroupNames.normalizeName(null));
        assertNull(GroupNames.normalizeName("<bold> </bold>&a<reset>"));
        assertNull(GroupNames.normalizeName("<red>A\tB</red>"));
        assertEquals("<click:open_url>", GroupNames.normalizeName("<click:open_url>"));
    }

    @Test
    void colorAcceptsOptionalHashAndStrictAsciiHex() {
        assertEquals(0x680CC3, GroupNames.parseColor("#680cc3"));
        assertEquals(0x00FF00, GroupNames.parseColor("00ff00"));
        assertEquals("#00FF00", GroupNames.colorHex(0xFF00FF00));
        for (String invalid : new String[] {"", "#FFF", "##123456", "#12345678", " 123456", "１２３４５６", "FF000Z"}) {
            assertNull(GroupNames.parseColor(invalid));
        }
        assertNull(GroupNames.parseColor(null));
    }
}
