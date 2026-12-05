package dmmessenger.server;

import dmmessenger.messenger.MessengerRepository.ChannelMessage;
import dmmessenger.messenger.MessengerRepository.SavedMessage;
import dmmessenger.network.MessengerEventPayload;
import dmmessenger.network.MessengerHistoryPayload;
import io.netty.buffer.Unpooled;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.DynamicRegistryManager;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MessengerVoiceEntryTest {
    private static final UUID SENDER = UUID.fromString("d0ab5678-90ab-cdef-0123-456789abcdef");
    private static final UUID VIEWER = UUID.fromString("e0ab5678-90ab-cdef-0123-456789abcdef");

    @Test
    void channelAndPrivateVoiceCarryStoredAuthorInEventsAndHistory() {
        var channelVoice = new ChannelMessage(3, "group", "8", "group", SENDER, "Actual_Sender",
                "Voice message", 19L, 3000, 100);
        var privateVoice = new SavedMessage(4, SENDER, "Actual_Sender", VIEWER, "Recipient",
                "Голосовое (0:03)", 20L, 3000, 200, null);
        assertRoundTrip("group:8", "GroupTitle", ServerRuntime.channelEntry(channelVoice, VIEWER),
                new MessengerHistoryPayload.MessageEntry(3, false, "Actual_Sender", 19, 3000, 100, true));
        assertRoundTrip(VIEWER.toString(), "Recipient", ServerRuntime.privateEntry(privateVoice, true),
                new MessengerHistoryPayload.MessageEntry(4, true, "Actual_Sender", 20, 3000, 200, false));
    }

    @Test
    void textEntriesKeepTheirExistingBodies() {
        var channelText = new ChannelMessage(3, "general", "general", "local", SENDER, "Actual_Sender",
                "Hello", null, 0, 100);
        var privateText = new SavedMessage(4, SENDER, "Actual_Sender", VIEWER, "Recipient", "Hello", null, 0, 200, null);
        assertEquals("[Л] Actual_Sender: Hello", ServerRuntime.channelEntry(channelText, VIEWER).body());
        assertEquals("Hello", ServerRuntime.privateEntry(privateText, true).body());
    }

    private static void assertRoundTrip(String dialog, String title, MessengerHistoryPayload.MessageEntry entry,
                                        MessengerHistoryPayload.MessageEntry expected) {
        var buffer = new RegistryByteBuf(Unpooled.buffer(), DynamicRegistryManager.EMPTY);
        try {
            MessengerEventPayload.CODEC.encode(buffer, new MessengerEventPayload(dialog, title, "", true, entry));
            assertEquals(expected, MessengerEventPayload.CODEC.decode(buffer).message());
            buffer.clear();
            MessengerHistoryPayload.CODEC.encode(buffer, new MessengerHistoryPayload(dialog, title, "", true, false, List.of(entry)));
            assertEquals(List.of(expected), MessengerHistoryPayload.CODEC.decode(buffer).messages());
        } finally {
            buffer.release();
        }
    }
}
