package dmmessenger.paper;

import dmmessenger.messenger.MessengerRepository.ChannelMessage;
import dmmessenger.messenger.MessengerRepository.SavedMessage;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT;
import static org.junit.jupiter.api.Assertions.assertEquals;

class MessengerVoiceEntryTest {
    private static final UUID SENDER = UUID.fromString("d0ab5678-90ab-cdef-0123-456789abcdef");
    private static final UUID VIEWER = UUID.fromString("e0ab5678-90ab-cdef-0123-456789abcdef");

    @Test
    void channelAndPrivateVoiceCarryStoredAuthorInEventsAndHistory() {
        var channelVoice = new ChannelMessage(3, "group", "8", "group", SENDER, "Actual_Sender",
                "Voice message", 19L, 3000, 100);
        var privateVoice = new SavedMessage(4, SENDER, "Actual_Sender", VIEWER, "Recipient",
                "Voice message", 20L, 3000, 200, null);
        assertRoundTrip("group:8", "GroupTitle", PaperMessenger.channelEntry(channelVoice, VIEWER),
                new Messages.MessageEntry(3, false, "Actual_Sender", 19, 3000, 100, true));
        assertRoundTrip(VIEWER.toString(), "Recipient", PaperMessenger.privateEntry(privateVoice, true),
                new Messages.MessageEntry(4, true, "Actual_Sender", 20, 3000, 200, false));
    }

    @Test
    void textEntriesKeepTheirExistingBodies() {
        var channelText = new ChannelMessage(3, "general", "general", "local", SENDER, "Actual_Sender",
                "Hello", null, 0, 100);
        var privateText = new SavedMessage(4, SENDER, "Actual_Sender", VIEWER, "Recipient", "Hello", null, 0, 200, null);
        assertEquals("[L] Actual_Sender: Hello", PaperMessenger.channelEntry(channelText, VIEWER).body());
        assertEquals("Hello", PaperMessenger.privateEntry(privateText, true).body());
    }

    private static void assertRoundTrip(String dialog, String title, Messages.MessageEntry entry, Messages.MessageEntry expected) {
        assertEquals(new Messages.MessengerEvent(dialog, title, "", true, expected),
                roundTrip(V5Protocol.MESSENGER_EVENT, new Messages.MessengerEvent(dialog, title, "", true, entry)));
        assertEquals(new Messages.MessengerHistory(dialog, title, "", true, false, List.of(expected)),
                roundTrip(V5Protocol.MESSENGER_HISTORY, new Messages.MessengerHistory(dialog, title, "", true, false, List.of(entry))));
    }

    private static <T> Object roundTrip(V5Protocol.Type<T> type, T message) {
        var frames = new ArrayList<byte[]>();
        new V5Frames.Sender(SERVER_TO_CLIENT).send(type, message, frames::add);
        assertEquals(1, frames.size());
        try (var reader = new V5Frames.Reader(SERVER_TO_CLIENT, new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES))) {
            return reader.accept(frames.getFirst(), true, 0).value();
        }
    }
}
