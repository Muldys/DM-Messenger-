package dmmessenger.security;

import dmmessenger.network.TabChatSendPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InputRulesTest {
    @Test void textRejectsControlsAndMalformedUnicodeButKeepsEmojiAndFormatting() {
        assertFalse(InputRules.text("a\nb", 500, false));
        assertFalse(InputRules.text("a\u202eb", 500, false));
        assertFalse(InputRules.text("\ud800", 500, false));
        assertFalse(InputRules.text("\udc00", 500, false));
        assertFalse(InputRules.text("a".repeat(501), 500, false));
        assertTrue(InputRules.text("<gradient:#FF0000:#0000FF>☺\ud83d\ude00</gradient>", 500, false));
        assertTrue(InputRules.text("", 128, true));
    }
    @Test void decoderRejectsOversizeFieldsBeforeDispatch() {
        var buf = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            buf.writeString("a".repeat(65));
            buf.writeString("message");
            assertThrows(io.netty.handler.codec.DecoderException.class, () -> TabChatSendPayload.CODEC.decode(buf));
        } finally { buf.release(); }
    }
}
