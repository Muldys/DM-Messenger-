package dmmessenger.protocol;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static dmmessenger.protocol.V5Protocol.Direction.CLIENT_TO_SERVER;
import static dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT;
import static org.junit.jupiter.api.Assertions.*;

class V5FramesTest {
    @Test
    void handshakeRequiresVersionAndBothTransportCapabilities() {
        int flags = V5Protocol.REQUIRED_CAPABILITIES;
        var welcome = new Messages.Welcome(5, flags);
        assertEquals(welcome, V5Protocol.negotiate(new Messages.Hello(5, flags | 128)).orElseThrow());
        assertTrue(V5Protocol.accepts(welcome));
        assertFalse(V5Protocol.accepts(new Messages.Welcome(5, flags | 128)));
        assertFalse(V5Protocol.accepts(new Messages.Welcome(4, flags)));
        assertTrue(V5Protocol.negotiate(new Messages.Hello(4, flags)).isEmpty());
        assertTrue(V5Protocol.negotiate(new Messages.Hello(5, V5Protocol.CAP_FRAGMENTS)).isEmpty());
        assertTrue(V5Protocol.negotiate(new Messages.Hello(5, -1)).isEmpty());
        assertArrayEquals(HexFormat.of().parseHex("010000000100000002000503"),
                frames(V5Protocol.HELLO, new Messages.Hello(5, flags)).get(0));
        assertRoundTrip(V5Protocol.HELLO, new Messages.Hello(5, flags));
        assertRoundTrip(V5Protocol.WELCOME, welcome);
    }

    @Test
    void voiceAvailabilityRequiresMutualSupportAndKeepsOldHandshakesValid() {
        int oldFlags = V5Protocol.REQUIRED_CAPABILITIES;
        int newFlags = oldFlags | V5Protocol.CAP_VOICE_AVAILABILITY;
        var oldWelcome = new Messages.Welcome(5, oldFlags);
        var newWelcome = new Messages.Welcome(5, newFlags);
        assertEquals(oldWelcome, V5Protocol.negotiate(new Messages.Hello(5, oldFlags)).orElseThrow());
        assertEquals(newWelcome, V5Protocol.negotiate(new Messages.Hello(5, newFlags | 128)).orElseThrow());
        assertTrue(V5Protocol.accepts(oldWelcome));
        assertTrue(V5Protocol.accepts(newWelcome));
        assertFalse(V5Protocol.accepts(new Messages.Welcome(5, V5Protocol.CAP_VOICE_AVAILABILITY)));
        assertFalse(V5Protocol.accepts(new Messages.Welcome(5, newFlags | 128)));
        assertRoundTrip(V5Protocol.VOICE_AVAILABILITY, new Messages.VoiceAvailability(true, false, true, false));
    }

    @Test
    void allNonAudioMessageModelsRoundTripWithoutPlatformTypes() {
        var group = new Messages.GroupEntry(3, "Group", "uuid", "Owner", true, 2, true, 0x7d24ff);
        var member = new Messages.MemberEntry("uuid", "Owner", true);
        var dialog = new Messages.DialogEntry("uuid", "Owner", "Prefix", true, "Hi", 3, 5);
        var player = new Messages.PlayerSearchEntry("uuid", "Owner", "Prefix", false);
        var entry = new Messages.MessageEntry(7, true, "Hi", 5, 800, 200, false);

        assertRoundTrip(V5Protocol.TAB_CHAT_SEND, new Messages.TabChatSend("group:3", "Hello"));
        assertRoundTrip(V5Protocol.GROUP_ACTION, new Messages.GroupAction("JOIN", 3, "", "secret"));
        assertRoundTrip(V5Protocol.MESSENGER_ACTION, new Messages.MessengerAction("HISTORY", "uuid", -1, ""));
        assertRoundTrip(V5Protocol.VOICE_REQUEST, new Messages.VoiceRequest(7));
        assertRoundTrip(V5Protocol.TABS_SYNC, new Messages.TabsSync(
                List.of(new Messages.TabEntry("group:3", "Group", "group:3", true, 0x7d24ff))));
        assertRoundTrip(V5Protocol.TAB_MESSAGE, new Messages.TabMessage<>("group:3", "{\"text\":\"Hello\"}"));
        assertRoundTrip(V5Protocol.OPEN_GROUPS_GUI, new Messages.OpenGroupsGui(-1));
        assertRoundTrip(V5Protocol.GROUPS_SNAPSHOT,
                new Messages.GroupsSnapshot(3, List.of(group), List.of(group), "Created", false, true));
        assertRoundTrip(V5Protocol.GROUP_DETAILS,
                new Messages.GroupDetails(3, "Group", "uuid", "Owner", true, false, 0x7d24ff, List.of(member)));
        assertRoundTrip(V5Protocol.OPEN_MESSENGER, new Messages.OpenMessenger("uuid", "Owner"));
        assertRoundTrip(V5Protocol.MESSENGER_DIALOGS, new Messages.MessengerDialogs(List.of(dialog), List.of(player)));
        assertRoundTrip(V5Protocol.MESSENGER_HISTORY,
                new Messages.MessengerHistory("uuid", "Owner", "Prefix", true, true, List.of(entry)));
        assertRoundTrip(V5Protocol.MESSENGER_EVENT, new Messages.MessengerEvent("uuid", "Owner", "Prefix", true, entry));
    }

    @Test
    void maximumVoiceUploadAndDownloadStayWithinPluginMessageCap() {
        byte[] audio = new byte[WireLimits.MAX_VOICE_BYTES];
        for (int i = 0; i < audio.length; i++) audio[i] = (byte) i;
        var upload = new Messages.VoiceSend("channel:global", 23_000, audio);
        var download = new Messages.VoiceData(5, 23_000, audio);

        var charged = new AtomicInteger();
        try (var reader = new V5Frames.Reader(CLIENT_TO_SERVER, quota(), bytes -> {
            assertEquals(0, charged.getAndAdd(bytes));
            return true;
        })) {
            var decoded = (Messages.VoiceSend) feed(reader, frames(V5Protocol.VOICE_SEND, upload), true).value();
            assertEquals(upload.targetUuid(), decoded.targetUuid());
            assertEquals(upload.durationMs(), decoded.durationMs());
            assertArrayEquals(audio, decoded.audioData());
            assertEquals(audio.length, charged.get());
        }
        try (var reader = new V5Frames.Reader(SERVER_TO_CLIENT, quota())) {
            var decoded = (Messages.VoiceData) feed(reader, frames(V5Protocol.VOICE_DATA, download), true).value();
            assertEquals(download.voiceId(), decoded.voiceId());
            assertEquals(download.durationMs(), decoded.durationMs());
            assertArrayEquals(audio, decoded.audioData());
        }
    }

    @Test
    void largeHistorySplitsOutsideTheVoicePath() {
        var messages = IntStream.rangeClosed(1, 50)
                .mapToObj(index -> new Messages.MessageEntry(index, false, "x".repeat(2000), 0, 0, index, true))
                .toList();
        var history = new Messages.MessengerHistory("uuid", "Owner", "", true, true, messages);
        var chunks = frames(V5Protocol.MESSENGER_HISTORY, history);
        assertTrue(chunks.size() > 1);
        try (var reader = new V5Frames.Reader(SERVER_TO_CLIENT, quota())) {
            assertEquals(history, feed(reader, chunks, true).value());
        }
    }

    @Test
    void sessionAndDirectionAreCheckedBeforeAssembly() {
        var reader = new V5Frames.Reader(CLIENT_TO_SERVER, quota(), bytes -> fail("upload was charged"));
        var hello = frames(V5Protocol.HELLO, new Messages.Hello(5, V5Protocol.CAPABILITIES)).get(0);
        var voice = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("uuid", 5, new byte[40_000])).get(0);
        var wrongDirection = frames(V5Protocol.VOICE_DATA, new Messages.VoiceData(5, 5, new byte[40_000])).get(0);
        assertThrows(WireDecodeException.class, () -> reader.accept(voice, false, 0));
        assertThrows(WireDecodeException.class, () -> reader.accept(wrongDirection, true, 0));
        assertThrows(WireDecodeException.class, () -> reader.accept(hello, true, 0));
        assertThrows(IllegalArgumentException.class, () -> new V5Frames.Sender(CLIENT_TO_SERVER)
                .send(V5Protocol.VOICE_DATA, new Messages.VoiceData(5, 5, new byte[0]), bytes -> fail()));
    }

    @Test
    void rejectsMalformedFramesAndIncompleteOrTrailingBodies() {
        var reader = new V5Frames.Reader(CLIENT_TO_SERVER, quota());
        byte[] request = frames(V5Protocol.VOICE_REQUEST, new Messages.VoiceRequest(4)).get(0);
        byte[] unknown = request.clone();
        unknown[0] = (byte) 200;
        byte[] truncatedVarLong = request.clone();
        truncatedVarLong[truncatedVarLong.length - 1] = (byte) 0x80;
        byte[] trailing = Arrays.copyOf(request, request.length + 1);
        ByteBuffer.wrap(trailing).putInt(5, 2);
        for (byte[] malformed : List.of(unknown, truncatedVarLong, trailing, Arrays.copyOf(request, request.length - 1),
                new byte[V5Frames.MAX_FRAME_BYTES + 1])) {
            assertThrows(WireDecodeException.class, () -> reader.accept(malformed, true, 0));
        }
        assertEquals(new Messages.VoiceRequest(4), reader.accept(request, true, 0).value());
    }

    @Test
    void missingDuplicateMisorderedOrMismatchedFragmentsClearPendingUpload() {
        var reader = new V5Frames.Reader(CLIENT_TO_SERVER, quota());
        var chunks = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("uuid", 5, new byte[80_000]));
        assertEquals(3, chunks.size());
        assertThrows(WireDecodeException.class, () -> reader.accept(chunks.get(1), true, 0));
        assertNull(reader.accept(chunks.get(0), true, 0));
        assertThrows(WireDecodeException.class, () -> reader.accept(chunks.get(0), true, 0));
        assertThrows(WireDecodeException.class, () -> reader.accept(chunks.get(1), true, 0));
        assertNull(reader.accept(chunks.get(0), true, 0));
        assertThrows(WireDecodeException.class, () -> reader.accept(chunks.get(chunks.size() - 1), true, 0));
        assertNull(reader.accept(chunks.get(0), true, 0));
        byte[] foreign = chunks.get(1).clone();
        ByteBuffer.wrap(foreign).putInt(1, 7);
        assertThrows(WireDecodeException.class, () -> reader.accept(foreign, true, 0));
        assertEquals(V5Protocol.VOICE_SEND, feed(reader, chunks, true).type());
    }

    @Test
    void quotaIsSharedAndReleasedOnCloseAndExpiry() {
        var chunks = frames(V5Protocol.VOICE_DATA,
                new Messages.VoiceData(2, 5, new byte[WireLimits.MAX_VOICE_BYTES]));
        var quota = quota();
        try (var first = new V5Frames.Reader(SERVER_TO_CLIENT, quota);
             var second = new V5Frames.Reader(SERVER_TO_CLIENT, quota)) {
            assertNull(first.accept(chunks.get(0), true, 0));
            assertThrows(WireDecodeException.class, () -> second.accept(chunks.get(0), true, 0));
            first.expire(V5Frames.ASSEMBLY_TIMEOUT_NANOS);
            assertNull(second.accept(chunks.get(0), true, V5Frames.ASSEMBLY_TIMEOUT_NANOS));
            assertThrows(WireDecodeException.class, () -> first.accept(chunks.get(1), true, V5Frames.ASSEMBLY_TIMEOUT_NANOS));
            second.close();
            assertEquals(V5Protocol.VOICE_DATA, feed(first, chunks, true).type());
        }
    }

    @Test
    void clearingOneConnectionLeavesOtherConnectionsFragmentsIntact() {
        var firstUpload = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("first", 5, new byte[40_000]));
        var secondUpload = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("second", 10, new byte[50_000]));
        var quota = quota();
        try (var first = new V5Frames.Reader(CLIENT_TO_SERVER, quota);
             var second = new V5Frames.Reader(CLIENT_TO_SERVER, quota)) {
            assertNull(first.accept(firstUpload.get(0), true, 0));
            assertNull(second.accept(secondUpload.get(0), true, 0));
            first.close();
            assertThrows(WireDecodeException.class, () -> first.accept(firstUpload.get(firstUpload.size() - 1), true, 0));
            var received = (Messages.VoiceSend) second.accept(secondUpload.get(secondUpload.size() - 1), true, 0).value();
            assertEquals("second", received.targetUuid());
            assertEquals(50_000, received.audioData().length);
        }
    }

    @Test
    void uploadBudgetIsCheckedBeforeKeepingAnyFragments() {
        var chunks = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("uuid", 5, new byte[70_000]));
        var attempts = new AtomicInteger();
        var reader = new V5Frames.Reader(CLIENT_TO_SERVER, quota(), bytes -> {
            assertEquals(70_000, bytes);
            attempts.incrementAndGet();
            return false;
        });
        byte[] incorrectSize = chunks.get(0).clone();
        ByteBuffer header = ByteBuffer.wrap(incorrectSize);
        header.putInt(5, header.getInt(5) + 1);
        assertThrows(WireDecodeException.class, () -> reader.accept(incorrectSize, true, 0));
        assertEquals(0, attempts.get());
        assertThrows(WireDecodeException.class, () -> reader.accept(chunks.get(0), true, 0));
        assertThrows(WireDecodeException.class, () -> reader.accept(chunks.get(1), true, 0));
        assertEquals(1, attempts.get());
    }

    @Test void quotaReloadKeepsExistingReservationsChargedUntilClosed() {
        var frames = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("uuid", 5, new byte[700_000]));
        var quota = new V5Frames.Quota(2 * V5Protocol.MAX_BODY_BYTES);
        try (var first = new V5Frames.Reader(CLIENT_TO_SERVER, quota);
             var second = new V5Frames.Reader(CLIENT_TO_SERVER, quota)) {
            assertNull(first.accept(frames.get(0), true, 0));
            assertNull(second.accept(frames.get(0), true, 0));
            quota.configure(V5Protocol.MAX_BODY_BYTES);
            try (var third = new V5Frames.Reader(CLIENT_TO_SERVER, quota)) {
                assertThrows(WireDecodeException.class, () -> third.accept(frames.get(0), true, 0));
                first.close();
                assertThrows(WireDecodeException.class, () -> third.accept(frames.get(0), true, 0));
                second.close();
                assertNull(third.accept(frames.get(0), true, 0));
            }
        }
    }

    @Test void configuredAssemblyTimeoutAppliesToAlreadyPendingMessages() {
        var frames = frames(V5Protocol.VOICE_SEND, new Messages.VoiceSend("uuid", 5, new byte[40_000]));
        var timeout = new java.util.concurrent.atomic.AtomicLong(9_000_000_000L);
        try (var reader = new V5Frames.Reader(CLIENT_TO_SERVER, quota(), bytes -> true, timeout::get)) {
            assertNull(reader.accept(frames.get(0), true, 0));
            reader.expire(6_000_000_000L);
            assertNotNull(reader.accept(frames.get(frames.size() - 1), true, 6_000_000_000L));
            assertNull(reader.accept(frames.get(0), true, 7_000_000_000L));
            timeout.set(1_000_000_000L);
            assertThrows(WireDecodeException.class, () -> reader.accept(frames.get(frames.size() - 1), true, 8_000_000_000L));
        }
    }

    private static <T> void assertRoundTrip(V5Protocol.Type<T> type, T value) {
        try (var reader = new V5Frames.Reader(type.direction(), quota())) {
            assertEquals(new V5Protocol.Message<>(type, value), feed(reader, frames(type, value), !type.handshake()));
        }
    }

    private static <T> List<byte[]> frames(V5Protocol.Type<T> type, T message) {
        var chunks = new ArrayList<byte[]>();
        new V5Frames.Sender(type.direction()).send(type, message, chunks::add);
        assertFalse(chunks.isEmpty());
        return chunks;
    }

    private static V5Protocol.Message<?> feed(V5Frames.Reader reader, List<byte[]> frames, boolean ready) {
        for (int index = 0; index < frames.size() - 1; index++) {
            assertEquals(V5Frames.MAX_FRAME_BYTES, frames.get(index).length);
            assertNull(reader.accept(frames.get(index), ready, 0));
        }
        assertTrue(frames.get(frames.size() - 1).length <= V5Frames.MAX_FRAME_BYTES);
        return reader.accept(frames.get(frames.size() - 1), ready, 0);
    }

    private static V5Frames.Quota quota() {
        return new V5Frames.Quota(V5Protocol.MAX_BODY_BYTES);
    }
}
