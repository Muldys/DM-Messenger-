package dmmessenger.client.ui;

import dmmessenger.format.ChatFormatter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Optional;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

import static org.junit.jupiter.api.Assertions.*;

class ModTextTest {
    @Test
    void voiceDurationFromSerializedComponentShowsOnlyItsVisibleText() {
        ClickEvent click = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:123");
        Component voice = Component.translatableWithFallback("dmmessenger.voice.play", "[▶ Голосовое %s]",
                Component.literal("0:").append(Component.literal("04")))
                .withStyle(style -> style.withColor(0x75B7FF).withClickEvent(click));
        Component decoded = Component.Serializer.fromJson(Component.Serializer.toJson(voice));
        assertNotNull(decoded);
        for (boolean english : new boolean[]{false, true}) {
            Component localized = ModText.localizeChatMessage(decoded, english);
            assertEquals(english ? "[▶ Voice 0:04]" : "[▶ Голосовое 0:04]", localized.getString());
            assertEquals(click, localized.getStyle().getClickEvent());
            assertEquals(0x75B7FF, localized.getStyle().getColor().getValue());
        }
    }

    @Test
    void throttlingNoticeFollowsModLanguage() {
        Component notice = Component.translatableWithFallback("dmmessenger.security.throttled", "fallback");
        assertEquals("[DM] Слишком много запросов. Повторите позже.", ModText.localizeChatMessage(notice, false).getString());
        assertEquals("[DM] Too many requests. Please try again later.", ModText.localizeChatMessage(notice, true).getString());
    }
    @Test
    void voiceDisabledNoticesFollowTheModLanguage() {
        Component notice = Component.translatableWithFallback("dmmessenger.voice.disabled_group", "English server fallback");
        assertEquals("[DM] В этой группе голосовые сообщения отключены.", ModText.localizeChatMessage(notice, false).getString());
        assertEquals("[DM] Voice messages are disabled in this group.", ModText.localizeChatMessage(notice, true).getString());
        assertEquals("[DM] Голосовые сообщения в групповых чатах отключены.", ModText.localizeChatMessage(
                Component.translatableWithFallback("dmmessenger.voice.disabled_groups", "fallback"), false).getString());
        assertEquals("[DM] В этом чате голосовые сообщения отключены.", ModText.localizeChatMessage(
                Component.translatableWithFallback("dmmessenger.voice.disabled_chat", "fallback"), false).getString());
    }

    @Test
    void localizedVoiceDenialKeepsBodyStyleAndColorsOnlyThePrefix() {
        ClickEvent click = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/groups list");
        HoverEvent hover = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Details"));
        Component notice = ChatFormatter.translatableNotice("dmmessenger.voice.disabled_group", "Голосовые отключены.")
                .withStyle(style -> style.withColor(0x55FFFF).withClickEvent(click).withHoverEvent(hover));
        assertEquals("[DM] Голосовые отключены.", notice.getString());

        Component localized = ModText.localizeChatMessage(notice, true);
        assertEquals("[DM] Voice messages are disabled in this group.", localized.getString());
        for (Component text : new Component[]{notice, localized}) {
            var styles = new ArrayList<Style>();
            text.visit((style, value) -> {
                if (!value.isEmpty()) styles.add(style);
                return Optional.empty();
            }, Style.EMPTY);
            assertEquals(2, styles.size());
            assertEquals(0xFFAA00, styles.get(0).getColor().getValue());
            assertEquals(0x55FFFF, styles.get(styles.size() - 1).getColor().getValue());
            assertEquals(click, styles.get(styles.size() - 1).getClickEvent());
            assertEquals(hover, styles.get(styles.size() - 1).getHoverEvent());
        }
    }

    @Test
    void emptyAudienceNoticePreservesConfiguredRussianText() {
        Component notice = Component.translatableWithFallback("dmmessenger.local.no_receivers", "Рядом никого нет");
        assertEquals("Рядом никого нет", ModText.localizeChatMessage(notice, false).getString());
        assertEquals("Nobody is close enough to hear you.", ModText.localizeChatMessage(notice, true).getString());
    }

    @Test
    void localizationPreservesVoiceClicksStylesAndLiteralPlayerContent() {
        ClickEvent click = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:123");
        Component input = Component.literal("[L] Steve » ").append(Component.translatableWithFallback(
                "dmmessenger.voice.play", "[▶ Голосовое %s]", "0:01")
                .withStyle(style -> style.withColor(0x75B7FF).withClickEvent(click)));
        Component output = ModText.localizeChatMessage(input, true);
        assertEquals("[L] Steve » [▶ Voice 0:01]", output.getString());
        assertEquals(click, output.getSiblings().get(0).getStyle().getClickEvent());
        assertEquals(0x75B7FF, output.getSiblings().get(0).getStyle().getColor().getValue());
        String literal = "[DM] Voice messages are disabled in this group.";
        Component playerText = Component.literal(literal).withStyle(style -> style.withColor(0x55FF55));
        Component unchanged = ModText.localizeChatMessage(playerText, false);
        assertEquals(literal, unchanged.getString());
        assertEquals(playerText.getStyle(), unchanged.getStyle());
        assertTrue(unchanged.getSiblings().isEmpty());
    }
}
