package dmmessenger.network;

import dmmessenger.config.SecurityOptions;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.protocol.WireDecodeException;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

/** Server-thread fragment state belongs to a connection and one authorization revision. */
public final class VoiceUploadAssembler implements AutoCloseable {
    private final Supplier<SecurityOptions.Transport> options;
    private final V5Frames.Quota quota;
    private final Map<Object, Upload> uploads = new IdentityHashMap<>();
    private record Upload(long revision, V5Frames.Reader reader) { }

    public VoiceUploadAssembler(Supplier<SecurityOptions.Transport> options) {
        this.options = java.util.Objects.requireNonNull(options);
        quota = new V5Frames.Quota(options.get().assemblyQuotaBytes());
    }

    public Messages.VoiceSend accept(Object connection, long revision, byte[] frame, long now, IntPredicate allowUploadBytes) {
        java.util.Objects.requireNonNull(connection);
        if (revision == 0L) { discard(connection); return null; }
        var upload = uploads.get(connection);
        if (upload != null && upload.revision() != revision) {
            discard(connection);
            upload = null;
        }
        quota.configure(options.get().assemblyQuotaBytes());
        if (upload == null) {
            upload = new Upload(revision, new V5Frames.Reader(V5Protocol.Direction.CLIENT_TO_SERVER, quota,
                    allowUploadBytes, () -> options.get().assemblyTimeoutSeconds() * 1_000_000_000L));
            uploads.put(connection, upload);
        }
        try {
            if (frame == null || frame.length == 0 || Byte.toUnsignedInt(frame[0]) != V5Protocol.VOICE_SEND.id())
                throw new WireDecodeException("Unexpected upload fragment type");
            var message = upload.reader().accept(frame, true, now);
            return message == null ? null : (Messages.VoiceSend) message.value();
        } catch (RuntimeException error) {
            discard(connection);
            throw error;
        }
    }

    public void expire(long now, BiPredicate<Object, Long> stillCurrent) {
        uploads.entrySet().removeIf(entry -> {
            var upload = entry.getValue();
            upload.reader().expire(now);
            if (stillCurrent.test(entry.getKey(), upload.revision())) return false;
            upload.reader().close();
            return true;
        });
    }

    public void discard(Object connection) {
        var upload = uploads.remove(connection);
        if (upload != null) upload.reader().close();
    }

    @Override public void close() {
        uploads.values().forEach(upload -> upload.reader().close());
        uploads.clear();
    }
}
