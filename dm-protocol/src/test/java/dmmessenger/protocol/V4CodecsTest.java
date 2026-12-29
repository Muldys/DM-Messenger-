package dmmessenger.protocol;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class V4CodecsTest {
    @Test
    void handshakeKeepsVersionFourAndNegotiatesOnlySupportedCapabilities() {
        var hello = new Messages.Hello(4, 128);
        assertWire(V4Codecs.HELLO, hello, "04 8001");
        var welcome = new Messages.Welcome(4, 0);
        assertWire(V4Codecs.WELCOME, welcome, "04 00");
        assertEquals(Optional.of(welcome), ProtocolVersion.negotiate(hello));
        assertEquals(Optional.empty(), ProtocolVersion.negotiate(new Messages.Hello(3, 0)));
        assertEquals(Optional.empty(), ProtocolVersion.negotiate(new Messages.Hello(4, -1)));
    }

    @Test
    void fabricVoiceAvailabilityIsOptionalAndKeepsChannelOrder() {
        int voice = ProtocolVersion.CAP_VOICE_AVAILABILITY;
        var oldWelcome = new Messages.Welcome(4, 0);
        var newWelcome = new Messages.Welcome(4, voice);
        assertEquals(oldWelcome, ProtocolVersion.negotiate(new Messages.Hello(4, 0)).orElseThrow());
        assertEquals(newWelcome, ProtocolVersion.negotiate(new Messages.Hello(4, voice | 128)).orElseThrow());
        assertTrue(ProtocolVersion.accepts(oldWelcome));
        assertTrue(ProtocolVersion.accepts(newWelcome));
        assertFalse(ProtocolVersion.accepts(new Messages.Welcome(4, voice | 128)));
        assertFalse(ProtocolVersion.accepts(new Messages.Welcome(3, 0)));
        assertWire(V4Codecs.VOICE_AVAILABILITY, new Messages.VoiceAvailability(true, false, true, false), "01 00 01 00");
        assertWire(V4Codecs.VOICE_AVAILABILITY, new Messages.VoiceAvailability(false, true, false, true), "00 01 00 01");
        assertThrows(WireDecodeException.class, () -> V4Codecs.VOICE_AVAILABILITY.decode(buffer("01 00 01")));
    }

    @Test
    void actionAndOpenPacketsRetainFieldOrderAndEncoding() {
        assertWire(V4Codecs.GROUP_ACTION, new Messages.GroupAction("JOIN", 130, "", "x"), "04 4a4f494e 8201 00 01 78");
        assertWire(V4Codecs.MESSENGER_ACTION, new Messages.MessengerAction("SEND", "x", -1, "😀"),
                "04 53454e44 01 78 ffffffffffffffffff01 04 f09f9880");
        assertWire(V4Codecs.OPEN_GROUPS_GUI, new Messages.OpenGroupsGui(-1), "ffffffff0f");
        assertWire(V4Codecs.OPEN_MESSENGER, new Messages.OpenMessenger("x", ""), "01 78 00");
        assertWire(V4Codecs.TAB_CHAT_SEND, new Messages.TabChatSend("g", "ё"), "01 67 02 d191");
    }

    @Test
    void groupAndTabPacketsRetainListOrderAndFixedWidthColors() {
        var group = new Messages.GroupEntry(7, "H", "u", "N", true, 2, false, 0xD200FF);
        var snapshot = new Messages.GroupsSnapshot(5, List.of(group), List.of(), "", false, true);
        assertWire(V4Codecs.GROUPS_SNAPSHOT, snapshot, "05 01 07 01 48 01 75 01 4e 01 02 00 00d200ff 00 00 00 01");
        var details = new Messages.GroupDetails(7, "H", "u", "N", true, false, 0xD200FF,
                List.of(new Messages.MemberEntry("u", "N", true)));
        assertWire(V4Codecs.GROUP_DETAILS, details, "07 01 48 01 75 01 4e 01 00 00d200ff 01 01 75 01 4e 01 02");
        var tabs = new Messages.TabsSync(List.of(new Messages.TabEntry("g", "G", "g", true, -1)));
        assertWire(V4Codecs.TABS_SYNC, tabs, "01 01 67 01 47 01 67 01 ffffffff");
    }

    @Test
    void historyDialogsAndEventsRetainNestedFieldOrder() {
        var dialogs = new Messages.MessengerDialogs(
                List.of(new Messages.DialogEntry("u", "N", "P", true, "X", 256, 2)),
                List.of(new Messages.PlayerSearchEntry("s", "S", "", false)));
        assertWire(V4Codecs.MESSENGER_DIALOGS, dialogs, "01 01 75 01 4e 01 50 01 01 58 8002 02 01 01 73 01 53 00 00");
        var message = new Messages.MessageEntry(5, false, "X", 7, 150, 256, true);
        var event = new Messages.MessengerEvent("u", "N", "P", true, message);
        assertWire(V4Codecs.MESSENGER_EVENT, event, "01 75 01 4e 01 50 01 05 00 01 58 07 9601 8002 01");
        var history = new Messages.MessengerHistory("u", "N", "P", true, false, List.of(message));
        assertWire(V4Codecs.MESSENGER_HISTORY, history, "01 75 01 4e 01 50 01 00 01 05 00 01 58 07 9601 8002 01");
    }

    @Test void allGroupVoiceModesRoundTripAndUnknownModesAreRejected() {
        for (int mode = 0; mode < 3; mode++) {
            var value = new Messages.GroupDetails(7,"H","u","N",false,true,0,List.of(),mode);
            byte[] body = encode(V4Codecs.GROUP_DETAILS,value,64);
            assertEquals(value,V4Codecs.GROUP_DETAILS.decode(WireBuffer.wrap(ByteBuffer.wrap(body))));
        }
        assertThrows(WireDecodeException.class, () -> V4Codecs.GROUP_DETAILS.decode(buffer("07 01 48 01 75 01 4e 00 01 00000000 00 03")));
    }

    @Test
    void formattedTextUsesTheSuppliedCodecAtTheOriginalOffset() {
        var codec = V4Codecs.tabMessage(WireCodec.of(WireBuffer::writeInt, WireBuffer::readInt));
        assertWire(codec, new Messages.TabMessage<>("g", 0x01234567), "01 67 01234567");
    }

    @Test
    void voicePacketsRetainByteArrayPrefixAndPermitTheExistingSizeLimit() {
        byte[] bytes = {1, 2, 3};
        var voiceData = new Messages.VoiceData(130, 256, bytes);
        var voiceSend = new Messages.VoiceSend("u", 256, bytes);
        assertArrayEquals(hex("8201 8002 03 010203"), encode(V4Codecs.VOICE_DATA, voiceData, 8));
        assertArrayEquals(hex("01 75 8002 03 010203"), encode(V4Codecs.VOICE_SEND, voiceSend, 8));
        var decoded = V4Codecs.VOICE_DATA.decode(buffer("8201 8002 03 010203"));
        assertEquals(130, decoded.voiceId());
        assertEquals(256, decoded.durationMs());
        assertArrayEquals(bytes, decoded.audioData());
        assertWire(V4Codecs.VOICE_REQUEST, new Messages.VoiceRequest(130), "8201");

        byte[] atLimit = new byte[WireLimits.MAX_VOICE_BYTES];
        atLimit[atLimit.length - 1] = -1;
        var upload = new Messages.VoiceSend("u", 256, atLimit);
        var decodedUpload = V4Codecs.VOICE_SEND.decode(WireBuffer.wrap(ByteBuffer.wrap(
                encode(V4Codecs.VOICE_SEND, upload, atLimit.length + 7))));
        assertEquals("u", decodedUpload.targetUuid());
        assertEquals(256, decodedUpload.durationMs());
        assertArrayEquals(atLimit, decodedUpload.audioData());
        assertThrows(IllegalArgumentException.class, () -> encode(V4Codecs.VOICE_SEND,
                new Messages.VoiceSend("u", 0, new byte[WireLimits.MAX_VOICE_BYTES + 1]), 8));
    }

    @Test
    void malformedLengthsAndTruncatedFieldsFailBeforeDecodingEntriesOrAudio() {
        assertThrows(WireDecodeException.class, () -> V4Codecs.TABS_SYNC.decode(buffer("ffffffff07")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.TABS_SYNC.decode(buffer("ffffffff0f")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.TABS_SYNC.decode(buffer("02 00")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.GROUP_DETAILS.decode(buffer("07 00 00 00 01 00 00d200")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.VOICE_DATA.decode(buffer("01 00 818040")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.VOICE_DATA.decode(buffer("01 00 ffffffff0f")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.VOICE_DATA.decode(buffer("01 00 808040")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.VOICE_SEND.decode(buffer("00 01 02 07")));
    }

    @Test
    void stringSizeChecksApplyToBytesAndUtf16CodeUnits() {
        assertThrows(WireDecodeException.class, () -> V4Codecs.TAB_CHAT_SEND.decode(buffer("c101")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.TAB_CHAT_SEND.decode(buffer("41 " + "61".repeat(65))));
        assertThrows(WireDecodeException.class, () -> V4Codecs.TAB_CHAT_SEND.decode(buffer("03 61")));
        assertThrows(IllegalArgumentException.class, () -> encode(V4Codecs.TAB_CHAT_SEND,
                new Messages.TabChatSend("😀".repeat(33), ""), 256));
        assertWire(V4Codecs.TAB_CHAT_SEND, new Messages.TabChatSend("😀".repeat(32), ""),
                "8001 " + "f09f9880".repeat(32) + " 00");
    }

    @Test
    void variableWidthIntegersUseSignedMinecraftEncodingAndRejectOverflow() {
        assertWire(V4Codecs.OPEN_GROUPS_GUI, new Messages.OpenGroupsGui(Integer.MIN_VALUE), "8080808008");
        assertWire(V4Codecs.OPEN_GROUPS_GUI, new Messages.OpenGroupsGui(Integer.MAX_VALUE), "ffffffff07");
        assertWire(V4Codecs.VOICE_REQUEST, new Messages.VoiceRequest(Long.MIN_VALUE), "80808080808080808001");
        assertWire(V4Codecs.VOICE_REQUEST, new Messages.VoiceRequest(Long.MAX_VALUE), "ffffffffffffffff7f");
        assertThrows(WireDecodeException.class, () -> V4Codecs.OPEN_GROUPS_GUI.decode(buffer("80")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.OPEN_GROUPS_GUI.decode(buffer("8080808010")));
        assertThrows(WireDecodeException.class, () -> V4Codecs.VOICE_REQUEST.decode(buffer("80808080808080808002")));
    }

    private static <T> void assertWire(WireCodec<T> codec, T value, String wireHex) {
        byte[] expected = hex(wireHex);
        assertArrayEquals(expected, encode(codec, value, expected.length));
        WireBuffer data = WireBuffer.wrap(ByteBuffer.wrap(expected));
        assertEquals(value, codec.decode(data));
        assertEquals(0, data.readableBytes());
    }

    private static <T> byte[] encode(WireCodec<T> codec, T value, int capacity) {
        ByteBuffer data = ByteBuffer.allocate(capacity);
        codec.encode(WireBuffer.wrap(data), value);
        data.flip();
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        return bytes;
    }

    private static WireBuffer buffer(String wireHex) {
        return WireBuffer.wrap(ByteBuffer.wrap(hex(wireHex)));
    }

    private static byte[] hex(String wireHex) {
        return HexFormat.of().parseHex(wireHex.replace(" ", ""));
    }
}
