package dmmessenger.client.ui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ChatInputTextTest {
    @Test
    void everyCommandPreservesOnlySlashCommandAndWhitespace() {
        for (String prefix : List.of("/customnickname ", "/msg ", "/m ", "/w ", "/tell ",
                "/r ", "/ac ", "/groups ", "/report ", "/unknown-command ", "/other:command ",
                "  /dmmessenger:customnickname   ", "//set ")) {
            String raw = prefix + "Hello everyone";
            ChatInputText.Range message = body(raw);
            assertEquals(prefix.length(), message.start(), prefix);
            assertEquals("Hello everyone", message.text(raw), prefix);
        }
    }

    @Test
    void commandWordCannotBeColoredAndEmptyArgumentCanReceiveFormatting() {
        for (String raw : List.of("/", "/msg", "/customnickname", "/unknown", " / text")) {
            assertNull(body(raw), raw);
        }
        String raw = "/customnickname   ";
        assertEquals(new ChatInputText.Range(raw.length(), raw.length()), body(raw));
        assertEquals("", body(raw).text(raw));
        assertEquals("hello /world", body("hello /world").text("hello /world"));
    }

    @Test
    void argumentsAreNotParsedAsRecipientsOrSubcommands() {
        assertEquals("Steve Hello", body("/msg Steve Hello").text("/msg Steve Hello"));
        assertEquals("rename 42 New name", body("/groups rename 42 New name").text("/groups rename 42 New name"));
        assertEquals("OfflinePlayer reason", body("/report OfflinePlayer reason").text("/report OfflinePlayer reason"));
        assertEquals("\"Two words\" Hello", body("/minecraft:msg \"Two words\" Hello").text("/minecraft:msg \"Two words\" Hello"));
    }

    @Test
    void intersectsSelectionsWithMessageInBothDirections() {
        String raw = "/msg Steve Hello there";
        ChatInputText.Range body = body(raw);
        assertEquals("Steve Hello", body.withSelection(2, 16).text(raw));
        assertEquals("Steve Hello", body.withSelection(16, 2).text(raw));
        assertNull(body.withSelection(0, body.start()));
        assertEquals("Steve Hello there", body.withSelection(3, 3).text(raw));
        assertEquals("Hello", body.withSelection(11, 16).text(raw));
        assertEquals("Hello", body("!Hello").withSelection(0, 6).text("!Hello"));
    }

    @Test
    void previewsAndClearsMessageColorsWithoutConsumingCommandPrefix() {
        String prefix = "/customnickname ";
        String gradient = TextColorPicker.decorate("Hello", 0x55FFFF, 0xD200FF);
        String raw = prefix + gradient;
        assertEquals("Hello", InputPreview.formatted(raw, body(raw)).getString());
        assertEquals("Hello", TextColorPicker.stripColors(body(raw).text(raw)));

        String recolored = prefix + TextColorPicker.decorate(TextColorPicker.stripColors(body(raw).text(raw)), 0xFF5555, null);
        assertEquals("/customnickname &#FF5555Hello&r", recolored);
        assertEquals("Hello", InputPreview.formatted(recolored, body(recolored)).getString());
        assertNull(InputPreview.formatted(prefix + "Hello", body(prefix + "Hello")));
    }

    private static ChatInputText.Range body(String raw) {
        return ChatInputText.chatBody(raw);
    }
}
