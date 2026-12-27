package dmmessenger.voice.simple;

import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Independent field fixtures: no upstream implementation or upstream packet classes. */
class SimpleVoicePacketsTest {
    private static final UUID SECRET = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final byte[] KEY = HexFormat.of().parseHex("00112233445566778899aabbccddeeff");
    private static final UUID PLAYER = UUID.fromString("10213243-5465-7687-98a9-bacbdcedfe0f");
    private static final UUID CHANNEL = UUID.fromString("ffeeddcc-bbaa-9988-7766-554433221100");

    @Test void secretRequestUsesFourBigEndianBytesAndRejectsExtraOrMissingData() throws Exception {
        assertEquals(20, SimpleVoicePackets.compatibility(new byte[]{0, 0, 0, 20}));
        assertEquals(20, SimpleVoicePackets.COMPATIBILITY);
        assertThrows(IOException.class, () -> SimpleVoicePackets.compatibility(new byte[]{20}));
        assertThrows(IOException.class, () -> SimpleVoicePackets.compatibility(new byte[]{0, 0, 0, 20, 0}));
    }

    @Test void disabledStateIsExactlyOneBooleanByte() throws Exception {
        assertFalse(SimpleVoicePackets.disabled(new byte[]{0}));
        assertTrue(SimpleVoicePackets.disabled(new byte[]{1}));
        assertThrows(IOException.class, () -> SimpleVoicePackets.disabled(new byte[0]));
        assertThrows(IOException.class, () -> SimpleVoicePackets.disabled(new byte[]{2}));
        assertThrows(IOException.class, () -> SimpleVoicePackets.disabled(new byte[]{1, 0}));
    }

    @Test void secretAnnouncementMatchesUnchangedClientFieldOrder() throws Exception {
        var wire = reader(SimpleVoicePackets.secret(SECRET, 24500, PLAYER, 1275, 37.5, "[2001:db8::1]:24500"));
        assertArrayEquals(KEY, readExactly(wire, 16));
        assertEquals(24500, wire.readInt());
        assertEquals(PLAYER, readUuid(wire));
        assertEquals(0, wire.readUnsignedByte(), "VOIP is codec ordinal zero");
        assertEquals(1275, wire.readInt());
        assertEquals(37.5, wire.readDouble());
        assertEquals(1000, wire.readInt());
        assertFalse(wire.readBoolean(), "Proximity adapter advertises no SVC groups");
        assertEquals("[2001:db8::1]:24500", readText(wire));
        assertFalse(wire.readBoolean(), "Recording is not advertised");
        assertEquals(-1, wire.read());
    }

    @Test void secretAnnouncementCanUseMinecraftHostWithoutAddingFields() throws Exception {
        byte[] payload = SimpleVoicePackets.secret(SECRET, 24454, PLAYER, 1275, 32, "");
        var wire = reader(payload);
        readExactly(wire, 16 + 4 + 16 + 1 + 4 + 8 + 4 + 1);
        assertEquals(0, wire.readUnsignedByte(), "Empty UTF-8 host is a zero-length VarInt");
        assertEquals(0, wire.readUnsignedByte(), "Final recording boolean immediately follows host");
        assertEquals(-1, wire.read());
    }

    @Test void proximitySoundPreservesChannelPlayerLongSequenceDistanceAndWhisperFlag() throws Exception {
        byte[] opus = {(byte) 0xf8, 0x11, 0x22, 0x33};
        long sequence = 0x0102030405060708L;
        var wire = reader(SimpleVoicePackets.sound(CHANNEL, PLAYER, opus, sequence, 23.75F, true));
        assertEquals(2, wire.readUnsignedByte());
        assertEquals(CHANNEL, readUuid(wire));
        assertEquals(PLAYER, readUuid(wire));
        assertArrayEquals(opus, readByteArray(wire));
        assertEquals(sequence, wire.readLong());
        assertEquals(23.75F, wire.readFloat());
        assertEquals(1, wire.readUnsignedByte(), "Whisper bit set; no optional category bit");
        assertEquals(-1, wire.read());
    }

    @Test void emptySoundPayloadIsAnEndMarkerWithItsOwnSequence() throws Exception {
        var wire = reader(SimpleVoicePackets.sound(CHANNEL, PLAYER, new byte[0], 91, 32, false));
        assertEquals(2, wire.readUnsignedByte());
        readUuid(wire);
        readUuid(wire);
        assertEquals(0, readByteArray(wire).length);
        assertEquals(91, wire.readLong());
        assertEquals(32F, wire.readFloat());
        assertEquals(0, wire.readUnsignedByte());
        assertEquals(-1, wire.read());
    }

    @Test void playerStatesUseFixedCountUtf8ByteLengthAndAbsentGroupMarker() throws Exception {
        var first = new SimpleVoicePackets.PlayerState(PLAYER, "Игрок", true, false);
        var second = new SimpleVoicePackets.PlayerState(CHANNEL, "Other", false, true);
        var one = reader(SimpleVoicePackets.state(first));
        assertState(one, PLAYER, "Игрок", true, false);
        assertEquals(-1, one.read());
        var many = reader(SimpleVoicePackets.states(List.of(first, second)));
        assertEquals(2, many.readInt(), "State count is int32, not a VarInt");
        assertState(many, PLAYER, "Игрок", true, false);
        assertState(many, CHANNEL, "Other", false, true);
        assertEquals(-1, many.read());
        assertArrayEquals(new byte[4], SimpleVoicePackets.states(List.of()));
    }

    @Test void removalAndControlPacketsHaveNoUnexpectedPayloadFields() throws Exception {
        var removed = reader(SimpleVoicePackets.removed(PLAYER));
        assertEquals(PLAYER, readUuid(removed));
        assertEquals(-1, removed.read());
        for (int type : new int[]{6, 8, 9, 10}) {
            assertArrayEquals(new byte[]{(byte) type}, SimpleVoicePackets.signal(type));
        }
    }

    @Test void clientEnvelopeReadsIndependentUuidAndLengthFixture() throws Exception {
        byte[] encrypted = new byte[160];
        Arrays.fill(encrypted, (byte) 0x5a);
        byte[] datagram = clientDatagram(encrypted, new byte[]{(byte) 0xa0, 1});
        var decoded = SimpleVoicePackets.clientEnvelope(datagram, datagram.length);
        assertEquals(PLAYER, decoded.playerId());
        assertArrayEquals(encrypted, decoded.encrypted());
    }

    @Test void clientEnvelopeRejectsTruncatedHeadersAndPayloadAtEveryBoundary() throws Exception {
        byte[] datagram = clientDatagram(new byte[29], new byte[]{29});
        for (int length = 0; length < datagram.length; length++) {
            byte[] truncated = Arrays.copyOf(datagram, length);
            assertThrows(IOException.class, () -> SimpleVoicePackets.clientEnvelope(truncated, 1275), "length=" + length);
        }
        assertThrows(IOException.class,
                () -> SimpleVoicePackets.clientEnvelope(clientDatagram(new byte[28], new byte[]{28}), 1275));
    }

    @Test void clientEnvelopeRejectsOversizeTrailingBytesAndWrongMarker() throws Exception {
        byte[] datagram = clientDatagram(new byte[29], new byte[]{29});
        assertThrows(IOException.class, () -> SimpleVoicePackets.clientEnvelope(datagram, datagram.length - 1));
        byte[] trailing = Arrays.copyOf(datagram, datagram.length + 1);
        assertThrows(IOException.class, () -> SimpleVoicePackets.clientEnvelope(trailing, 1275));
        datagram[0] = 0;
        assertThrows(IOException.class, () -> SimpleVoicePackets.clientEnvelope(datagram, 1275));
    }

    @Test void clientEnvelopeRejectsUnterminatedOverflowAndOutOfBoundVarInts() throws Exception {
        for (byte[] length : new byte[][]{
                {(byte) 0x80},
                {(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0},
                {(byte) 0xff, (byte) 0xff, (byte) 0xff, (byte) 0xff, 0x0f},
                {(byte) 0x80, (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x08},
                {(byte) 0x80, 0x10}
        }) {
            byte[] datagram = clientDatagram(new byte[0], length);
            assertThrows(IOException.class, () -> SimpleVoicePackets.clientEnvelope(datagram, 1275));
        }
    }

    @Test void codecEncryptedPayloadCanBeReadWithIndependentStandardJcaGcm() throws Exception {
        byte[] plain = HexFormat.of().parseHex("0104f8112233010203040506070801");
        byte[] encrypted = SimpleVoicePackets.encrypt(SECRET, plain);
        assertEquals(12 + plain.length + 16, encrypted.length);
        assertArrayEquals(plain, independentDecrypt(encrypted));
    }

    @Test void codecCanReadIndependentlyWrittenGcmAuthenticationMessage() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var output = new DataOutputStream(bytes);
        output.writeByte(5);
        writeUuid(output, PLAYER);
        output.write(KEY);
        byte[] plain = bytes.toByteArray();
        byte[] iv = HexFormat.of().parseHex("0102030405060708090a0b0c");
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"), new GCMParameterSpec(128, iv));
        var encrypted = new ByteArrayOutputStream();
        encrypted.write(iv);
        encrypted.write(cipher.doFinal(plain));
        assertArrayEquals(plain, SimpleVoicePackets.decrypt(SECRET, encrypted.toByteArray()));
    }

    @Test void serverEnvelopeOmitsClientUuidAndDecryptsToTheControlMessage() throws Exception {
        var wire = reader(SimpleVoicePackets.serverDatagram(SECRET, new byte[]{10}));
        assertEquals(255, wire.readUnsignedByte());
        byte[] encrypted = readByteArray(wire);
        assertEquals(29, encrypted.length);
        assertEquals(-1, wire.read());
        assertArrayEquals(new byte[]{10}, independentDecrypt(encrypted));
    }

    private static void assertState(DataInputStream wire, UUID player, String name, boolean disabled, boolean disconnected) throws IOException {
        assertEquals(disabled, wire.readBoolean());
        assertEquals(disconnected, wire.readBoolean());
        assertEquals(player, readUuid(wire));
        assertEquals(name, readText(wire));
        assertFalse(wire.readBoolean(), "No group UUID follows for proximity-only players");
    }

    private static DataInputStream reader(byte[] bytes) { return new DataInputStream(new ByteArrayInputStream(bytes)); }
    private static UUID readUuid(DataInputStream input) throws IOException { return new UUID(input.readLong(), input.readLong()); }
    private static void writeUuid(DataOutputStream output, UUID id) throws IOException {
        output.writeLong(id.getMostSignificantBits());
        output.writeLong(id.getLeastSignificantBits());
    }
    private static byte[] readExactly(DataInputStream input, int length) throws IOException {
        byte[] result = input.readNBytes(length);
        if (result.length != length) throw new EOFException();
        return result;
    }
    private static byte[] readByteArray(DataInputStream input) throws IOException {
        int length = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int current = input.readUnsignedByte();
            length |= (current & 0x7f) << shift;
            if ((current & 0x80) == 0) return readExactly(input, length);
        }
        throw new IOException("Invalid fixture length");
    }
    private static String readText(DataInputStream input) throws IOException { return new String(readByteArray(input), StandardCharsets.UTF_8); }
    private static byte[] clientDatagram(byte[] encrypted, byte[] encodedLength) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var output = new DataOutputStream(bytes);
        output.writeByte(255);
        writeUuid(output, PLAYER);
        output.write(encodedLength);
        output.write(encrypted);
        return bytes.toByteArray();
    }
    private static byte[] independentDecrypt(byte[] encrypted) throws Exception {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"),
                new GCMParameterSpec(128, Arrays.copyOfRange(encrypted, 0, 12)));
        return cipher.doFinal(Arrays.copyOfRange(encrypted, 12, encrypted.length));
    }
}
