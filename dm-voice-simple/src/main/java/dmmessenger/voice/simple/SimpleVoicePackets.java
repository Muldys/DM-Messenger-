package dmmessenger.voice.simple;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.UUID;

/** Independent, bounded wire codec for Simple Voice Chat compatibility version 20. */
public final class SimpleVoicePackets {
    public static final int COMPATIBILITY = 20;
    public static final String VERSION = "1.21.1-2.6.22";
    public static final String REQUEST_SECRET = "voicechat:request_secret", SECRET = "voicechat:secret";
    public static final String UPDATE_STATE = "voicechat:update_state", STATE = "voicechat:state";
    public static final String STATES = "voicechat:states", REMOVE_STATE = "voicechat:remove_state";
    public static final int MIC = 1, PLAYER_SOUND = 2, AUTHENTICATE = 5, AUTHENTICATED = 6;
    public static final int PING = 7, KEEP_ALIVE = 8, CHECK = 9, CHECKED = 10;
    private static final SecureRandom RANDOM = new SecureRandom();
    private SimpleVoicePackets() { }

    public record PlayerState(UUID playerId, String name, boolean disabled, boolean disconnected) { }
    public record Envelope(UUID playerId, byte[] encrypted) { }
    @FunctionalInterface interface Writer { void write(DataOutputStream output) throws IOException; }

    static byte[] encode(Writer writer) {
        try {
            var bytes = new ByteArrayOutputStream();
            writer.write(new DataOutputStream(bytes));
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }

    static DataInputStream input(byte[] bytes) { return new DataInputStream(new ByteArrayInputStream(bytes)); }
    static void complete(DataInputStream input) throws IOException {
        if (input.available() != 0) throw new IOException("Trailing packet data");
    }
    static void uuid(DataOutputStream output, UUID id) throws IOException {
        output.writeLong(id.getMostSignificantBits()); output.writeLong(id.getLeastSignificantBits());
    }
    static UUID uuid(DataInputStream input) throws IOException { return new UUID(input.readLong(), input.readLong()); }
    static byte[] key(UUID secret) {
        return ByteBuffer.allocate(16).putLong(secret.getMostSignificantBits()).putLong(secret.getLeastSignificantBits()).array();
    }
    static void varInt(DataOutputStream output, int value) throws IOException {
        do { int part = value & 127; value >>>= 7; output.writeByte(value == 0 ? part : part | 128); } while (value != 0);
    }
    static int varInt(DataInputStream input, int maximum) throws IOException {
        long value = 0;
        for (int i = 0; i < 5; i++) {
            int part = input.readUnsignedByte();
            value |= (long) (part & 127) << (i * 7);
            if ((part & 128) == 0) {
                if (value > maximum) throw new IOException("Packet length exceeds limit");
                return (int) value;
            }
        }
        throw new IOException("Invalid VarInt");
    }
    static void bytes(DataOutputStream output, byte[] bytes) throws IOException { varInt(output, bytes.length); output.write(bytes); }
    static byte[] bytes(DataInputStream input, int maximum) throws IOException {
        int length = varInt(input, maximum);
        if (length > input.available()) throw new EOFException("Truncated byte array");
        return input.readNBytes(length);
    }
    static void text(DataOutputStream output, String text) throws IOException { bytes(output, text.getBytes(StandardCharsets.UTF_8)); }

    public static int compatibility(byte[] payload) throws IOException {
        var input = input(payload); int version = input.readInt(); complete(input); return version;
    }
    public static boolean disabled(byte[] payload) throws IOException {
        var input = input(payload); int value = input.readUnsignedByte(); complete(input);
        if (value > 1) throw new IOException("Invalid boolean");
        return value != 0;
    }
    public static byte[] secret(UUID secret, int port, UUID player, int mtu, double distance, String host) {
        return encode(output -> {
            output.write(key(secret)); output.writeInt(port); uuid(output, player); output.writeByte(0);
            output.writeInt(mtu); output.writeDouble(distance); output.writeInt(1000);
            output.writeBoolean(false); text(output, host); output.writeBoolean(false);
        });
    }
    private static void state(DataOutputStream output, PlayerState player) throws IOException {
        output.writeBoolean(player.disabled()); output.writeBoolean(player.disconnected()); uuid(output, player.playerId());
        text(output, player.name()); output.writeBoolean(false);
    }
    public static byte[] state(PlayerState player) { return encode(output -> state(output, player)); }
    public static byte[] states(java.util.List<PlayerState> players) {
        return encode(output -> { output.writeInt(players.size()); for (var player : players) state(output, player); });
    }
    public static byte[] removed(UUID player) { return encode(output -> uuid(output, player)); }
    public static byte[] signal(int type) { return new byte[]{(byte) type}; }
    public static byte[] sound(UUID channel, UUID player, byte[] opus, long sequence, float distance, boolean whisper) {
        return encode(output -> {
            output.writeByte(PLAYER_SOUND); uuid(output, channel); uuid(output, player); bytes(output, opus);
            output.writeLong(sequence); output.writeFloat(distance); output.writeByte(whisper ? 1 : 0);
        });
    }
    public static Envelope clientEnvelope(byte[] datagram, int mtu) throws IOException {
        if (datagram.length > mtu) throw new IOException("Oversize datagram");
        var input = input(datagram);
        if (input.readUnsignedByte() != 255) throw new IOException("Invalid marker");
        UUID player = uuid(input); byte[] encrypted = bytes(input, mtu); complete(input);
        if (encrypted.length < 29) throw new IOException("Truncated encrypted packet");
        return new Envelope(player, encrypted);
    }
    public static byte[] encrypt(UUID secret, byte[] plain) throws GeneralSecurityException {
        byte[] iv = new byte[12]; RANDOM.nextBytes(iv);
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(secret), "AES"), new GCMParameterSpec(128, iv));
        byte[] encrypted = cipher.doFinal(plain);
        byte[] result = new byte[iv.length + encrypted.length];
        System.arraycopy(iv, 0, result, 0, iv.length); System.arraycopy(encrypted, 0, result, iv.length, encrypted.length);
        return result;
    }
    public static byte[] decrypt(UUID secret, byte[] encrypted) throws GeneralSecurityException {
        if (encrypted.length < 29) throw new GeneralSecurityException("Truncated packet");
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(secret), "AES"), new GCMParameterSpec(128, encrypted, 0, 12));
        return cipher.doFinal(encrypted, 12, encrypted.length - 12);
    }
    public static byte[] serverDatagram(UUID secret, byte[] plain) throws GeneralSecurityException {
        byte[] encrypted = encrypt(secret, plain);
        return encode(output -> { output.writeByte(255); bytes(output, encrypted); });
    }
}
