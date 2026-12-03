package dmmessenger.client.network;

import dmmessenger.protocol.WireDecodeException;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.Bootstrap;
import net.minecraft.SharedConstants;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.util.Identifier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComponentJsonTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
    }

    @Test
    void parsesAdventureComponentJsonWithTranslationAndVoiceClick() {
        String json = """
                {"bold":true,"color":"#680CC3","clickEvent":{"action":"suggest_command","value":"__dm_voice:42"},
                 "font":"dm_messenger:default","extra":[{"italic":true,"text":" [play]"}],
                 "translate":"dm_messenger.voice.chat","fallback":"Voice message %s","with":["0:05"]}
                """;
        var text = ComponentJson.decode(json, DynamicRegistryManager.EMPTY);
        var content = assertInstanceOf(TranslatableTextContent.class, text.getContent());
        assertEquals("dm_messenger.voice.chat", content.getKey());
        assertEquals("Voice message %s", content.getFallback());
        assertEquals("Voice message 0:05 [play]", text.getString());
        var style = text.getStyle();
        assertEquals(0x680cc3, style.getColor().getRgb());
        assertTrue(style.isBold());
        assertEquals(Identifier.of("dm_messenger:default"), style.getFont());
        assertEquals(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:42"), style.getClickEvent());
        assertTrue(text.getSiblings().getFirst().getStyle().isItalic());
    }

    @Test
    void rejectsDeepAndMalformedComponentsWithoutDecodingThem() {
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "[".repeat(128) + "\"message\"" + "]".repeat(128), DynamicRegistryManager.EMPTY));
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "{\"text\":\"unfinished", DynamicRegistryManager.EMPTY));
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "{'text':'nonstandard quoting'}", DynamicRegistryManager.EMPTY));
        assertEquals("literal {}[]", ComponentJson.decode(
                "{\"text\":\"literal {}[]\"}", DynamicRegistryManager.EMPTY).getString());
    }

    @Test
    void framePayloadUsesRawPluginMessageBytes() {
        var bytes = new byte[] {1, 0, 0, 0, 1, 0, 0, 0, 2, 0, 5, 3};
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            PaperFramePayload.CODEC.encode(buffer, new PaperFramePayload(bytes));
            assertArrayEquals(bytes, ByteBufUtil.getBytes(buffer));
            assertArrayEquals(bytes, PaperFramePayload.CODEC.decode(buffer).bytes());
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }
}
