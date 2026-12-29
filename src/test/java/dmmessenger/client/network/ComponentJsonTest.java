package dmmessenger.client.network;

import dmmessenger.protocol.WireDecodeException;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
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
        var text = ComponentJson.decode(json, RegistryAccess.EMPTY);
        var content = assertInstanceOf(TranslatableContents.class, text.getContents());
        assertEquals("dm_messenger.voice.chat", content.getKey());
        assertEquals("Voice message %s", content.getFallback());
        assertEquals("Voice message 0:05 [play]", text.getString());
        var style = text.getStyle();
        assertEquals(0x680cc3, style.getColor().getValue());
        assertTrue(style.isBold());
        assertEquals(new net.minecraft.network.chat.FontDescription.Resource(Identifier.parse("dm_messenger:default")), style.getFont());
        assertEquals(new ClickEvent.SuggestCommand("__dm_voice:42"), style.getClickEvent());
        assertTrue(text.getSiblings().getFirst().getStyle().isItalic());
    }

    @Test
    void preservesLegacyHoverAndModernClickEvents() {
        var legacy = ComponentJson.decode("""
                {"text":"open","clickEvent":{"action":"open_url","value":"https://example.test/"},
                 "hoverEvent":{"action":"show_text","contents":{"text":"Details","bold":true}}}
                """, RegistryAccess.EMPTY);
        assertEquals(new ClickEvent.OpenUrl(java.net.URI.create("https://example.test/")), legacy.getStyle().getClickEvent());
        var hover = assertInstanceOf(net.minecraft.network.chat.HoverEvent.ShowText.class, legacy.getStyle().getHoverEvent());
        assertEquals("Details", hover.value().getString());
        assertTrue(hover.value().getStyle().isBold());
        var modern = ComponentJson.decode("""
                {"text":"voice","click_event":{"action":"suggest_command","command":"__dm_voice:42"}}
                """, RegistryAccess.EMPTY);
        assertEquals(new ClickEvent.SuggestCommand("__dm_voice:42"), modern.getStyle().getClickEvent());
    }

    @Test
    void preservesLegacyClipboardAndEntityHover() {
        var text = ComponentJson.decode("""
                {"text":"player","clickEvent":{"action":"copy_to_clipboard","value":"copied text"},
                 "hoverEvent":{"action":"show_entity","contents":{"type":"minecraft:player",
                  "id":"00000000-0000-0000-0000-000000000001","name":{"text":"Player"}}}}
                """, RegistryAccess.EMPTY);
        assertEquals(new ClickEvent.CopyToClipboard("copied text"), text.getStyle().getClickEvent());
        var hover = assertInstanceOf(net.minecraft.network.chat.HoverEvent.ShowEntity.class, text.getStyle().getHoverEvent());
        assertEquals(java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), hover.entity().uuid);
        assertEquals("Player", hover.entity().name.orElseThrow().getString());
    }

    @Test
    void rejectsMalformedLegacyEventsAsWireErrors() {
        for (String event : new String[]{
                "\"clickEvent\":{}", "\"clickEvent\":{\"action\":[]}",
                "\"clickEvent\":{\"action\":\"change_page\",\"value\":\"invalid\"}",
                "\"hoverEvent\":{\"contents\":{\"text\":\"hover\"}}",
                "\"hoverEvent\":{\"action\":{}}"}) {
            assertThrows(WireDecodeException.class, () -> ComponentJson.decode("{\"text\":\"message\"," + event + "}", RegistryAccess.EMPTY));
        }
    }

    @Test
    void rejectsDeepAndMalformedComponentsWithoutDecodingThem() {
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "[".repeat(128) + "\"message\"" + "]".repeat(128), RegistryAccess.EMPTY));
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "{\"text\":\"unfinished", RegistryAccess.EMPTY));
        assertThrows(WireDecodeException.class, () -> ComponentJson.decode(
                "{'text':'nonstandard quoting'}", RegistryAccess.EMPTY));
        assertEquals("literal {}[]", ComponentJson.decode(
                "{\"text\":\"literal {}[]\"}", RegistryAccess.EMPTY).getString());
    }

    @Test
    void framePayloadUsesRawPluginMessageBytes() {
        var bytes = new byte[] {1, 0, 0, 0, 1, 0, 0, 0, 2, 0, 5, 3};
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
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
