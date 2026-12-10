package dmmessenger.client.ui;

import dmmessenger.format.ChatFormatter;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ModTextTest {
    @Test
    void throttlingNoticeFollowsModLanguage() {
        Text notice = Text.translatableWithFallback("dmmessenger.security.throttled", "fallback");
        assertEquals("[DM] Слишком много запросов. Повторите позже.", ModText.localizeChatMessage(notice, false).getString());
        assertEquals("[DM] Too many requests. Please try again later.", ModText.localizeChatMessage(notice, true).getString());
    }
    @Test
    void voiceDisabledNoticesFollowTheModLanguage() {
        Text notice = Text.translatableWithFallback("dmmessenger.voice.disabled_group", "English server fallback");
        assertEquals("[DM] В этой группе голосовые сообщения отключены.", ModText.localizeChatMessage(notice, false).getString());
        assertEquals("[DM] Voice messages are disabled in this group.", ModText.localizeChatMessage(notice, true).getString());
        assertEquals("[DM] Голосовые сообщения в групповых чатах отключены.", ModText.localizeChatMessage(
                Text.translatableWithFallback("dmmessenger.voice.disabled_groups", "fallback"), false).getString());
        assertEquals("[DM] В этом чате голосовые сообщения отключены.", ModText.localizeChatMessage(
                Text.translatableWithFallback("dmmessenger.voice.disabled_chat", "fallback"), false).getString());
    }

    @Test
    void localizedVoiceDenialKeepsBodyStyleAndColorsOnlyThePrefix() {
        ClickEvent click = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/groups list");
        HoverEvent hover = new HoverEvent(HoverEvent.Action.SHOW_TEXT, Text.literal("Details"));
        Text notice = ChatFormatter.translatableNotice("dmmessenger.voice.disabled_group", "Голосовые отключены.")
                .styled(style -> style.withColor(0x55FFFF).withClickEvent(click).withHoverEvent(hover));
        assertEquals("[DM] Голосовые отключены.", notice.getString());

        Text localized = ModText.localizeChatMessage(notice, true);
        assertEquals("[DM] Voice messages are disabled in this group.", localized.getString());
        for (Text text : new Text[]{notice, localized}) {
            var styles = new ArrayList<Style>();
            text.visit((style, value) -> {
                if (!value.isEmpty()) styles.add(style);
                return Optional.empty();
            }, Style.EMPTY);
            assertEquals(2, styles.size());
            assertEquals(0xFFAA00, styles.getFirst().getColor().getRgb());
            assertEquals(0x55FFFF, styles.getLast().getColor().getRgb());
            assertEquals(click, styles.getLast().getClickEvent());
            assertEquals(hover, styles.getLast().getHoverEvent());
        }
    }

    @Test
    void emptyAudienceNoticePreservesConfiguredRussianText() {
        Text notice = Text.translatableWithFallback("dmmessenger.local.no_receivers", "Рядом никого нет");
        assertEquals("Рядом никого нет", ModText.localizeChatMessage(notice, false).getString());
        assertEquals("Nobody is close enough to hear you.", ModText.localizeChatMessage(notice, true).getString());
    }

    @Test
    void localizationPreservesVoiceClicksStylesAndLiteralPlayerContent() {
        ClickEvent click = new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:123");
        Text input = Text.literal("[L] Steve » ").append(Text.translatableWithFallback(
                "dmmessenger.voice.play", "[▶ Голосовое %s]", "0:01")
                .styled(style -> style.withColor(0x75B7FF).withClickEvent(click)));
        Text output = ModText.localizeChatMessage(input, true);
        assertEquals("[L] Steve » [▶ Voice 0:01]", output.getString());
        assertEquals(click, output.getSiblings().getFirst().getStyle().getClickEvent());
        assertEquals(0x75B7FF, output.getSiblings().getFirst().getStyle().getColor().getRgb());
        String literal = "[DM] Voice messages are disabled in this group.";
        Text playerText = Text.literal(literal).styled(style -> style.withColor(0x55FF55));
        Text unchanged = ModText.localizeChatMessage(playerText, false);
        assertEquals(literal, unchanged.getString());
        assertEquals(playerText.getStyle(), unchanged.getStyle());
        assertTrue(unchanged.getSiblings().isEmpty());
    }
}
