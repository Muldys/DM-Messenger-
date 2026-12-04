package dmmessenger.protocol;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;

/** Framing for an ordered plugin-message channel. A reader belongs to one connection. */
public final class V5Frames {
    // Vanilla's serverbound decoder limits unrecognized channels to 32,767 bytes.
    public static final int MAX_FRAME_BYTES = 32_766;
    static final int HEADER_BYTES = 1 + Integer.BYTES + Integer.BYTES + 1;
    static final int CHUNK_BYTES = MAX_FRAME_BYTES - HEADER_BYTES;
    static final long ASSEMBLY_TIMEOUT_NANOS = Duration.ofSeconds(5).toNanos();

    private V5Frames() { }

    public static final class Sender {
        private final V5Protocol.Direction direction;
        private int sequence;

        public Sender(V5Protocol.Direction direction) {
            this.direction = direction;
        }

        public <T> void send(V5Protocol.Type<T> type, T value, Consumer<byte[]> recipient) {
            if (type.direction() != direction) {
                throw new IllegalArgumentException("Invalid outgoing message direction");
            }
            BodyWriter writer = new BodyWriter(type.maxBodyBytes());
            type.codec().encode(writer, value);
            byte[] body = writer.bytes.toByteArray();
            int transfer = ++sequence;
            for (int offset = 0, index = 0; offset < body.length; offset += CHUNK_BYTES, index++) {
                int length = Math.min(CHUNK_BYTES, body.length - offset);
                byte[] frame = ByteBuffer.allocate(HEADER_BYTES + length)
                        .put((byte) type.id()).putInt(transfer).putInt(body.length).put((byte) index)
                        .put(body, offset, length).array();
                recipient.accept(frame);
            }
        }
    }

    /** Shared quota for all readers serviced by one thread. */
    public static final class Quota {
        private int limit;
        private int reserved;

        public Quota(int limit) {
            configure(limit);
        }

        /** Existing reservations remain charged if an administrator lowers the limit. */
        public void configure(int limit) {
            if (limit < V5Protocol.MAX_BODY_BYTES) {
                throw new IllegalArgumentException("Quota must fit one maximum-sized message");
            }
            this.limit = limit;
        }

        private boolean reserve(int bytes) {
            if (bytes > limit - reserved) return false;
            reserved += bytes;
            return true;
        }

        private void release(int bytes) {
            reserved -= bytes;
        }
    }

    public static final class Reader implements AutoCloseable {
        private final V5Protocol.Direction direction;
        private final Quota quota;
        private final IntPredicate allowVoiceUploadBytes;
        private final LongSupplier timeoutNanos;
        private Assembly pending;

        public Reader(V5Protocol.Direction direction, Quota quota) {
            this(direction, quota, bytes -> true);
        }

        public Reader(V5Protocol.Direction direction, Quota quota, IntPredicate allowVoiceUploadBytes) {
            this(direction, quota, allowVoiceUploadBytes, () -> ASSEMBLY_TIMEOUT_NANOS);
        }

        public Reader(V5Protocol.Direction direction, Quota quota, IntPredicate allowVoiceUploadBytes, LongSupplier timeoutNanos) {
            this.direction = direction;
            this.quota = quota;
            this.allowVoiceUploadBytes = allowVoiceUploadBytes;
            this.timeoutNanos = timeoutNanos;
        }

        /**
         * Returns a message once complete, or null while receiving fragments. Any malformed frame
         * drops this connection's pending assembly.
         */
        public V5Protocol.Message<?> accept(byte[] frame, boolean negotiated, long now) {
            expire(now);
            try {
                return readFrame(frame, negotiated, now);
            } catch (WireDecodeException exception) {
                close();
                throw exception;
            }
        }

        private V5Protocol.Message<?> readFrame(byte[] frame, boolean negotiated, long now) {
            if (frame.length <= HEADER_BYTES || frame.length > MAX_FRAME_BYTES) {
                throw new WireDecodeException("Invalid plugin message frame size");
            }
            ByteBuffer input = ByteBuffer.wrap(frame);
            V5Protocol.Type<?> type = V5Protocol.type(Byte.toUnsignedInt(input.get()));
            if (type == null || type.direction() != direction || type.handshake() == negotiated) {
                throw new WireDecodeException("Message unavailable in this session");
            }
            int transfer = input.getInt();
            int total = input.getInt();
            int index = Byte.toUnsignedInt(input.get());
            int offset = index * CHUNK_BYTES;
            if (total <= offset || total > type.maxBodyBytes()
                    || input.remaining() != Math.min(CHUNK_BYTES, total - offset)) {
                throw new WireDecodeException("Invalid fragment size or index");
            }

            if (pending == null) {
                if (index != 0) throw new WireDecodeException("Missing first fragment");
                if (type == V5Protocol.VOICE_SEND) checkUploadBudget(input, total);
                if (total <= CHUNK_BYTES) return decode(type, input);
                if (!quota.reserve(total)) throw new WireDecodeException("Fragment quota exhausted");
                pending = new Assembly(type, transfer, total, now);
            }
            if (pending.type != type || pending.transfer != transfer
                    || pending.total != total || pending.nextIndex != index) {
                throw new WireDecodeException("Unexpected fragment");
            }

            int length = input.remaining();
            input.get(pending.body, offset, length);
            pending.nextIndex++;
            if (offset + length < total) return null;
            try {
                return decode(type, ByteBuffer.wrap(pending.body));
            } finally {
                close();
            }
        }

        private void checkUploadBudget(ByteBuffer input, int total) {
            WireBuffer header = WireBuffer.wrap(input.duplicate());
            header.readString(WireLimits.MAX_TARGET);
            header.readVarInt();
            int audioBytes = header.readVarInt();
            int prefixBytes = input.remaining() - header.readableBytes();
            if (audioBytes <= 0 || audioBytes > WireLimits.MAX_VOICE_BYTES || total - prefixBytes != audioBytes) {
                throw new WireDecodeException("Invalid voice upload length");
            }
            if (!allowVoiceUploadBytes.test(audioBytes)) throw new WireDecodeException("Voice upload budget exhausted");
        }

        public void expire(long now) {
            if (pending != null && now - pending.started >= timeoutNanos.getAsLong()) close();
        }

        @Override
        public void close() {
            if (pending == null) return;
            quota.release(pending.total);
            pending = null;
        }
    }

    private static <T> V5Protocol.Message<T> decode(V5Protocol.Type<T> type, ByteBuffer body) {
        WireBuffer wire = WireBuffer.wrap(body);
        T value = type.codec().decode(wire);
        if (wire.readableBytes() != 0) throw new WireDecodeException("Trailing bytes in message body");
        return new V5Protocol.Message<>(type, value);
    }

    private static final class Assembly {
        private final V5Protocol.Type<?> type;
        private final int transfer;
        private final int total;
        private final long started;
        private final byte[] body;
        private int nextIndex;

        private Assembly(V5Protocol.Type<?> type, int transfer, int total, long started) {
            this.type = type;
            this.transfer = transfer;
            this.total = total;
            this.started = started;
            body = new byte[total];
        }
    }

    private static final class BodyWriter extends WireBuffer {
        private final int limit;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private BodyWriter(int limit) {
            this.limit = limit;
        }

        @Override
        public int readableBytes() { return 0; }

        @Override
        protected int readUnsignedByte() { throw new UnsupportedOperationException(); }

        @Override
        protected void readBytes(byte[] destination) { throw new UnsupportedOperationException(); }

        @Override
        protected void writeByte(int value) {
            requireCapacity(1);
            bytes.write(value);
        }

        @Override
        protected void writeBytes(byte[] source) {
            requireCapacity(source.length);
            bytes.writeBytes(source);
        }

        private void requireCapacity(int count) {
            if (count > limit - bytes.size()) {
                throw new IllegalArgumentException("Message body exceeds " + limit + " bytes");
            }
        }
    }
}
