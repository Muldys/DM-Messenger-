package dmmessenger.client.network;

import dmmessenger.protocol.WireDecodeException;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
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
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void parsesAdventureComponentJsonWithTranslationAndVoiceClick() {
        String json = """
                {"bold":true,"color":"#680CC3","clickEvent":{"action":"suggest_command","value":"__dm_voice:42"},
                 "font":"dm_messenger:default","extra":[{"italic":true,"text":" [play]"}],
                 "translate":"dm_messenger.voice.chat","fallback":"Voice message %s","with":["0:05"]}
                """;
        var text = ComponentJson.decode(json);
        var content = assertInstanceOf(TranslatableContents.class, text.getContents());
        assertEquals("dm_messenger.voice.chat", content.getKey());
        assertEquals("Voice message %s", content.getFallback());
        assertEquals("Voice message 0:05 [play]", text.getString());
        var style = text.getStyle();
        assertEquals(0x680cc3, style.getColor().getValue());
        assertTrue(style.isBold());
        assertEquals(new ResourceLocation("dm_messenger:default"), style.getFont());
        assertEquals(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:42"), style.getClickEvent());
        assertTrue(text.getSiblings().get(0).getStyle().isItalic());
    }

    @Test
    void preservesLegacyHoverAndModernClickEvents() {
        var legacy = ComponentJson.decode("""
                {"text":"open","clickEvent":{"action":"open_url","value":"https://example.test/"},
                 "hoverEvent":{"action":"show_text","contents":{"text":"Details","bold":true}}}
                """);
        assertEquals(new ClickEvent(ClickEvent.Action.OPEN_URL, "https://example.test/"), legacy.getStyle().getClickEvent());
        var hover = legacy.getStyle().getHoverEvent().getValue(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT);
        assertEquals("Details", hover.getString());
        assertTrue(hover.getStyle().isBold());
        var modern = ComponentJson.decode("""
                {"text":"voice","click_event":{"action":"suggest_command","command":"__dm_voice:42"}}
                """);
        assertEquals(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "__dm_voice:42"), modern.getStyle().getClickEvent());
    }

    @Test
    void preservesLegacyClipboardAndEntityHover() {
        var text = ComponentJson.decode("""
                {"text":"player","clickEvent":{"action":"copy_to_clipboard","value":"copied text"},
                 "hoverEvent":{"action":"show_entity","contents":{"type":"minecraft:player",
                  "id":"00000000-0000-0000-0000-000000000001","name":{"text":"Player"}}}}
                """);
        assertEquals(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, "copied text"), text.getStyle().getClickEvent());
        var hover = text.getStyle().getHoverEvent().getValue(net.minecraft.network.chat.HoverEvent.Action.SHOW_ENTITY);
        assertEquals(java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), hover.id);
        assertEquals("Player", hover.name.getString());
    }

    @Test
    void rejectsMalformedLegacyEventsAsWireErrors() {
        for (String event : new String[]{
                "\"clickEvent\":{}", "\"clickEvent\":{\"action\":[]}",
                "\"clickEvent\":{\"action\":\"change_page\",\"value\":\"invalid\"}",
                "\"hoverEvent\":{\"contents\":{\"text\":\"hover\"}}",
                "\"hoverEvent\":{\"action\":{}}"}) {
            assertThrows(WireDecodeException.class, () -> ComponentJson.decode("{\"text\":\"message\"," + event + "}"));
        }
    }

    @Test
    void rejectsDeepAndMalformedComponentsWithoutDecodingThem() {
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "[".repeat(128) + "\"message\"" + "]".repeat(128)));
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "{\"text\":\"unfinished"));
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "{'text':'nonstandard quoting'}"));
        assertEquals("literal {}[]", ComponentJson.decode(
                "{\"text\":\"literal {}[]\"}").getString());
    }

    @Test
    void framePayloadUsesRawPluginMessageBytes() {
        var bytes = new byte[] {1, 0, 0, 0, 1, 0, 0, 0, 2, 0, 5, 3};
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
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
