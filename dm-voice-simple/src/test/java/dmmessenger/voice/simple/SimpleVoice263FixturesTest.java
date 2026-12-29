package dmmessenger.voice.simple;

import org.junit.jupiter.api.Test;
import java.util.HexFormat;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed vectors verified with the unmodified Fabric SVC 2.6.28+26.3 packet codecs. */
class SimpleVoice263FixturesTest {
    @Test void native263GroupCodecsMatchCreateJoinCatalogueAcknowledgementAndNonSpatialSound() throws Exception {
        var create = SimpleVoicePackets.createGroup(hex("04526f6f6d010270770002"));
        assertEquals("Room", create.name()); assertEquals("pw", create.password()); assertEquals(2, create.type());
        var join = SimpleVoicePackets.joinGroup(hex("00112233445566778899aabbccddeeff01027077"));
        assertEquals(PLAYER, join.id()); assertEquals("pw", join.password());
        assertArrayEquals(hex("00112233445566778899aabbccddeeff04526f6f6d0100000002"), SimpleVoicePackets.addGroup(PLAYER,"Room",true));
        assertArrayEquals(hex("0100112233445566778899aabbccddeeff00"), SimpleVoicePackets.joinedGroup(PLAYER,false));
        assertArrayEquals(hex("0300112233445566778899aabbccddeeff00112233445566778899aabbccddeeff03f8fffe000000000000000700"),
                SimpleVoicePackets.groupSound(PLAYER,PLAYER,hex("f8fffe"),7));
    }

    @Test void malformedAndOversizeGroupRequestsAreRejectedBeforeTheRepository() {
        assertThrows(java.io.IOException.class, () -> SimpleVoicePackets.createGroup(hex("04526f6f6d020270770002")));
        assertThrows(java.io.IOException.class, () -> SimpleVoicePackets.createGroup(hex("04526f6f6d010270770003")));
        assertThrows(java.io.IOException.class, () -> SimpleVoicePackets.joinGroup(hex("00112233445566778899aabbccddeeff0102707700")));
    }
    private static final UUID PLAYER = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final UUID SECRET = UUID.fromString("10213243-5465-7687-98a9-bacbdcedfe0f");
    private static final UUID CHANNEL = UUID.fromString("ffeeddcc-bbaa-9988-7766-554433221100");
    private static byte[] hex(String value) { return HexFormat.of().parseHex(value); }

    @Test void minecraft263StillRequestsCompatibility20() throws Exception {
        assertEquals(SimpleVoicePackets.COMPATIBILITY, SimpleVoicePackets.compatibility(hex("00000014")));
    }

    @Test void secretReplyMatches263DecoderFieldsWithoutGroupOrRecordingFeatures() {
        assertArrayEquals(hex("102132435465768798a9bacbdcedfe0f00005f8700112233445566778899aabbccddeeff"
                + "00000004004040000000000000000003e800096c6f63616c686f737400"),
                SimpleVoicePackets.secret(SECRET, 24455, PLAYER, 1024, 32, "localhost"));
    }

    @Test void unicodePlayerStateMatches263Serializer() {
        assertArrayEquals(hex("010000112233445566778899aabbccddeeff08d0a2d0b5d181d18200"),
                SimpleVoicePackets.state(new SimpleVoicePackets.PlayerState(PLAYER, "Тест", true, false)));
    }

    @Test void incomingMicAndOutgoingSoundKeep263FieldOrderAndWhisperFlag() throws Exception {
        var microphone = SimpleVoicePackets.input(hex("03f8fffe000000000000000701"));
        byte[] silence = SimpleVoicePackets.bytes(microphone, 1275);
        assertArrayEquals(hex("f8fffe"), silence);
        assertEquals(7, microphone.readLong());
        assertTrue(microphone.readBoolean());
        SimpleVoicePackets.complete(microphone);
        assertArrayEquals(hex("02ffeeddccbbaa9988776655443322110000112233445566778899aabbccddeeff"
                + "03f8fffe00000000000000074200000001"),
                SimpleVoicePackets.sound(CHANNEL, PLAYER, silence, 7, 32, true));
    }
}
