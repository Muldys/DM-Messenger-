package dmmessenger.client.ui;

import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import org.junit.jupiter.api.Test;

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
        assertEquals(literal, ModText.localizeChatMessage(Text.literal(literal), false).getString());
    }
}
