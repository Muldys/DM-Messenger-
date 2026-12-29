package dmmessenger.voice.plasmo;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Bounded subset of MessagePack used by the official pv-addon-groups protocol 1. */
final class PvGroupsCodec {
    static final int MAX_REQUEST = 8192, MAX_RESPONSE = 262_144;
    record Envelope(String type, String requestId, Map<String, Object> body) { }
    private PvGroupsCodec() { }

    static Envelope request(byte[] bytes) throws IOException {
        if (bytes.length == 0 || bytes.length > MAX_REQUEST) throw new IOException("Groups frame size");
        var envelope = map(read(bytes));
        String type = text(envelope, "type", 40, false), id = text(envelope, "requestId", 64, false);
        Object payload = envelope.get("payload");
        if (!(payload instanceof byte[] data) || data.length > MAX_REQUEST) throw new IOException("Groups payload");
        return new Envelope(type, id, map(read(data)));
    }
    static byte[] envelope(String type, String requestId, Object body) {
        return envelopeBytes(type, requestId, encode(body));
    }
    static byte[] envelopeBytes(String type, String requestId, byte[] body) {
        var values = new LinkedHashMap<String,Object>(); values.put("type", type);
        if (requestId != null && !requestId.isEmpty()) values.put("requestId", requestId);
        values.put("payload", body);
        return encode(values);
    }
    /** Kotlin's sealed serializer writes the serial name followed by the concrete map. */
    static byte[] result(String result) {
        byte[] name = encode(result), value = encode(Map.of());
        byte[] out = Arrays.copyOf(name, name.length + value.length);
        System.arraycopy(value, 0, out, name.length, value.length); return out;
    }
    static UUID uuid(Map<String,Object> map, String field, boolean nullable) throws IOException {
        Object value = map.get(field);
        if (value == null && nullable) return null;
        if (!(value instanceof byte[] bytes) || bytes.length != 16) throw new IOException("Groups UUID");
        var buffer = ByteBuffer.wrap(bytes); return new UUID(buffer.getLong(), buffer.getLong());
    }
    static byte[] uuid(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
    static String text(Map<String,Object> map, String key, int limit, boolean nullable) throws IOException {
        Object value = map.get(key);
        if (value == null && nullable) return null;
        if (!(value instanceof String text) || text.length() > limit) throw new IOException("Groups text");
        return text;
    }
    static int integer(Map<String,Object> map, String key) throws IOException {
        if (!(map.get(key) instanceof Long number) || number < 0 || number > Integer.MAX_VALUE) throw new IOException("Groups integer");
        return number.intValue();
    }
    @SuppressWarnings("unchecked") static Map<String,Object> map(Object value) throws IOException {
        if (!(value instanceof Map<?,?>)) throw new IOException("Groups map"); return (Map<String,Object>) value;
    }
    static Object read(byte[] bytes) throws IOException {
        var input = new Reader(bytes); Object value = input.value(0);
        if (input.in.available() != 0) throw new IOException("Trailing groups bytes"); return value;
    }
    static byte[] encode(Object value) {
        try {
            var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes); write(output, value, 0);
            if (bytes.size() > MAX_RESPONSE) throw new IllegalArgumentException("Groups response size");
            return bytes.toByteArray();
        } catch (IOException impossible) { throw new UncheckedIOException(impossible); }
    }
    private static void write(DataOutputStream out, Object value, int depth) throws IOException {
        if (depth > 16) throw new IOException("Groups depth");
        if (value == null) out.writeByte(0xc0);
        else if (value instanceof Boolean flag) out.writeByte(flag ? 0xc3 : 0xc2);
        else if (value instanceof String text) {
            byte[] data = text.getBytes(StandardCharsets.UTF_8); int length = data.length;
            if (length < 32) out.writeByte(0xa0 | length);
            else if (length <= 255) { out.writeByte(0xd9); out.writeByte(length); }
            else { out.writeByte(0xda); out.writeShort(length); }
            out.write(data);
        } else if (value instanceof byte[] data) {
            if (data.length <= 255) { out.writeByte(0xc4); out.writeByte(data.length); }
            else if (data.length <= 65535) { out.writeByte(0xc5); out.writeShort(data.length); }
            else { out.writeByte(0xc6); out.writeInt(data.length); }
            out.write(data);
        } else if (value instanceof Number number) {
            long n = number.longValue();
            if (n >= 0 && n < 128) out.writeByte((int)n);
            else if (n >= -32 && n < 0) out.writeByte((int)n);
            else { out.writeByte(0xd3); out.writeLong(n); }
        } else if (value instanceof Map<?,?> map) {
            if (map.size() < 16) out.writeByte(0x80 | map.size());
            else { out.writeByte(0xde); out.writeShort(map.size()); }
            for (var entry : map.entrySet()) { write(out, entry.getKey(), depth + 1); write(out, entry.getValue(), depth + 1); }
        } else if (value instanceof Collection<?> values) {
            if (values.size() < 16) out.writeByte(0x90 | values.size());
            else { out.writeByte(0xdc); out.writeShort(values.size()); }
            for (Object child : values) write(out, child, depth + 1);
        } else throw new IOException("Unsupported groups value");
    }
    private static final class Reader {
        final DataInputStream in;
        int nodes;
        Reader(byte[] bytes) { in = new DataInputStream(new ByteArrayInputStream(bytes)); }
        Object value(int depth) throws IOException {
            if (++nodes > 2048 || depth > 16) throw new IOException("Groups complexity");
            int kind = in.readUnsignedByte();
            if (kind < 128) return (long) kind;
            if (kind >= 224) return (long)(byte)kind;
            if ((kind & 0xe0) == 0xa0) return string(kind & 31);
            if ((kind & 0xf0) == 0x80) return mapValue(kind & 15, depth);
            if ((kind & 0xf0) == 0x90) return array(kind & 15, depth);
            return switch (kind) {
                case 0xc0 -> null; case 0xc2 -> false; case 0xc3 -> true;
                case 0xc4 -> bytes(in.readUnsignedByte()); case 0xc5 -> bytes(in.readUnsignedShort()); case 0xc6 -> bytes(in.readInt());
                case 0xcc -> (long)in.readUnsignedByte(); case 0xcd -> (long)in.readUnsignedShort(); case 0xce -> Integer.toUnsignedLong(in.readInt());
                case 0xd0 -> (long)in.readByte(); case 0xd1 -> (long)in.readShort(); case 0xd2 -> (long)in.readInt(); case 0xcf, 0xd3 -> in.readLong();
                case 0xd9 -> string(in.readUnsignedByte()); case 0xda -> string(in.readUnsignedShort()); case 0xdb -> string(in.readInt());
                case 0xdc -> array(in.readUnsignedShort(), depth); case 0xdd -> array(in.readInt(), depth);
                case 0xde -> mapValue(in.readUnsignedShort(), depth); case 0xdf -> mapValue(in.readInt(), depth);
                default -> throw new IOException("Unsupported groups encoding");
            };
        }
        byte[] bytes(int size) throws IOException {
            if (size < 0 || size > MAX_REQUEST || size > in.available()) throw new IOException("Groups byte length");
            return in.readNBytes(size);
        }
        String string(int size) throws IOException {
            if (size > 2048) throw new IOException("Groups string length");
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes(size))).toString();
        }
        Map<String,Object> mapValue(int size, int depth) throws IOException {
            if (size < 0 || size > 128) throw new IOException("Groups map length");
            var result = new LinkedHashMap<String,Object>();
            for (int i = 0; i < size; i++) {
                Object key = value(depth + 1);
                if (!(key instanceof String text) || result.containsKey(text)) throw new IOException("Groups map key");
                result.put(text, value(depth + 1));
            }
            return result;
        }
        List<Object> array(int size, int depth) throws IOException {
            if (size < 0 || size > 256) throw new IOException("Groups array length");
            var values = new ArrayList<Object>(size);
            for (int i = 0; i < size; i++) values.add(value(depth + 1)); return values;
        }
    }
}
