package dmmessenger.groups;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupAppearanceTest {
    @Test
    void gradientAndStyleTagsDoNotCountTowardVisibleLimit() {
        String gradient = "<gradient:#680CC3:#D200FF><bold>123456789012345😀</bold></gradient>";
        assertEquals("123456789012345😀", GroupAppearance.plainName(gradient));
        assertEquals(16, GroupAppearance.visibleNameLength(gradient));
        assertEquals(17, GroupAppearance.visibleNameLength(gradient + "!"));
        assertEquals(0, GroupAppearance.visibleNameLength("<bold></bold>&a<reset>"));
    }

    @Test
    void formattingOverridesBaseColorOnlyWithinItsScope() {
        Component name = GroupAppearance.renderName(
                "A<gradient:#680CC3:#D200FF><bold>😀B</bold></gradient><color:#00FF00>C</color>D",
                GroupAppearance.DEFAULT_COLOR);
        assertEquals("A😀BCD", name.getString());
        var colors = new ArrayList<Integer>();
        var bold = new ArrayList<Boolean>();
        name.visit((style, part) -> {
            if (!part.isEmpty()) {
                colors.add(style.getColor().getValue());
                bold.add(style.isBold());
                assertNull(style.getClickEvent());
                assertNull(style.getHoverEvent());
            }
            return Optional.empty();
        }, Style.EMPTY);
        assertEquals(List.of(0x55FFFF, 0x680CC3, 0xD200FF, 0x00FF00, 0x55FFFF), colors);
        assertFalse(bold.get(0));
        assertTrue(bold.get(1));
        assertTrue(bold.get(2));
        assertFalse(bold.get(bold.size() - 1));
    }

    @Test
    void unknownAndMalformedTagsRemainVisible() {
        String name = "<red!><gradient:#FFFFFFFFF:#D200FF>A</gradient><click:run_command:/x>";
        assertEquals(name, GroupAppearance.plainName(name));
        assertEquals(name.length(), GroupAppearance.visibleNameLength(name));
        assertEquals("<gradient:#680CC3:#D200FF>A", GroupAppearance.plainName("<gradient:#680CC3:#D200FF>A"));
    }

    @Test
    void rgbColorsRequireSixHexDigits() {
        assertEquals(0x680CC3, GroupAppearance.parseColor("#680cc3"));
        assertEquals(0x00FF00, GroupAppearance.parseColor("00ff00"));
        assertEquals("#00FF00", GroupAppearance.colorHex(0x00FF00));
        for (String invalid : new String[] {"", "#", "#FFF", "##123456", "#12345678", " 123456", "１２３４５６", "FF000Z"}) {
            assertNull(GroupAppearance.parseColor(invalid));
        }
        assertNull(GroupAppearance.parseColor(null));
    }
}
