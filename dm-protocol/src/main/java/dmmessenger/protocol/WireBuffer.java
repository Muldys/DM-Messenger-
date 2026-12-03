package dmmessenger.protocol;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Binary primitives used by protocol v4. The buffer must be scoped to the current payload. */
public abstract class WireBuffer {
    public abstract int readableBytes();

    protected abstract int readUnsignedByte();

    protected abstract void readBytes(byte[] bytes);

    protected abstract void writeByte(int value);

    protected abstract void writeBytes(byte[] bytes);

    public static WireBuffer wrap(ByteBuffer bytes) {
        return new WireBuffer() {
            @Override
            public int readableBytes() {
                return bytes.remaining();
            }

            @Override
            protected int readUnsignedByte() {
                return Byte.toUnsignedInt(bytes.get());
            }

            @Override
            protected void readBytes(byte[] destination) {
                bytes.get(destination);
            }

            @Override
            protected void writeByte(int value) {
                bytes.put((byte) value);
            }

            @Override
            protected void writeBytes(byte[] source) {
                bytes.put(source);
            }
        };
    }

    public final int readVarInt() {
        int value = 0;
        for (int shift = 0; shift < 32; shift += 7) {
            int next = readByte();
            if (shift == 28 && (next & 0xF0) != 0) {
                throw new WireDecodeException("VarInt exceeds 32 bits");
            }
            value |= (next & 0x7F) << shift;
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new WireDecodeException("VarInt exceeds 5 bytes");
    }

    public final void writeVarInt(int value) {
        writeVarLong(Integer.toUnsignedLong(value));
    }

    public final long readVarLong() {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int next = readByte();
            if (shift == 63 && (next & 0xFE) != 0) {
                throw new WireDecodeException("VarLong exceeds 64 bits");
            }
            value |= (long) (next & 0x7F) << shift;
            if ((next & 0x80) == 0) {
                return value;
            }
        }
        throw new WireDecodeException("VarLong exceeds 10 bytes");
    }

    public final void writeVarLong(long value) {
        while ((value & ~0x7FL) != 0) {
            writeByte((int) (value & 0x7F) | 0x80);
            value >>>= 7;
        }
        writeByte((int) value);
    }

    public final int readInt() {
        requireReadable(Integer.BYTES);
        return (readUnsignedByte() << 24) | (readUnsignedByte() << 16)
                | (readUnsignedByte() << 8) | readUnsignedByte();
    }

    public final void writeInt(int value) {
        writeByte(value >>> 24);
        writeByte(value >>> 16);
        writeByte(value >>> 8);
        writeByte(value);
    }

    public final boolean readBoolean() {
        return readByte() != 0;
    }

    public final void writeBoolean(boolean value) {
        writeByte(value ? 1 : 0);
    }

    public final String readString() {
        return readString(WireLimits.MAX_STRING);
    }

    public final String readString(int maxChars) {
        String text = new String(readByteArray(maxChars * 3), StandardCharsets.UTF_8);
        if (text.length() > maxChars) {
            throw new WireDecodeException("String exceeds " + maxChars + " UTF-16 code units");
        }
        return text;
    }

    public final void writeString(String text) {
        writeString(text, WireLimits.MAX_STRING);
    }

    public final void writeString(String text, int maxChars) {
        if (text.length() > maxChars) {
            throw new IllegalArgumentException("String exceeds " + maxChars + " UTF-16 code units");
        }
        writeByteArray(text.getBytes(StandardCharsets.UTF_8), maxChars * 3);
    }

    public final byte[] readByteArray(int maxBytes) {
        int length = readLength(maxBytes);
        requireReadable(length);
        byte[] bytes = new byte[length];
        readBytes(bytes);
        return bytes;
    }

    public final void writeByteArray(byte[] bytes, int maxBytes) {
        if (bytes.length > maxBytes) {
            throw new IllegalArgumentException("Byte array exceeds " + maxBytes + " bytes");
        }
        writeVarInt(bytes.length);
        writeBytes(bytes);
    }

    // Every v4 list entry occupies at least one byte. Avoid allocating from the untrusted count.
    final <T> List<T> readList(WireCodec<T> elementCodec) {
        int size = readLength(Integer.MAX_VALUE);
        requireReadable(size);
        List<T> entries = new ArrayList<>(Math.min(size, 64));
        for (int index = 0; index < size; index++) {
            entries.add(elementCodec.decode(this));
        }
        return entries;
    }

    final <T> void writeList(List<T> entries, WireCodec<T> elementCodec) {
        writeVarInt(entries.size());
        for (T entry : entries) {
            elementCodec.encode(this, entry);
        }
    }

    private int readByte() {
        requireReadable(1);
        return readUnsignedByte();
    }

    private int readLength(int max) {
        int length = readVarInt();
        if (length < 0 || length > max) {
            throw new WireDecodeException("Invalid length " + length + ", maximum " + max);
        }
        return length;
    }

    private void requireReadable(int length) {
        if (length > readableBytes()) {
            throw new WireDecodeException("Truncated payload");
        }
    }
}
