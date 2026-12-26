package dmmessenger.voice;

import java.util.Objects;
import java.util.UUID;

/** A transient encoded audio frame or end-of-utterance marker, never persisted. */
public record LiveVoiceFrame(UUID playerId, UUID sessionId, long sequence, double distance,
                             Kind kind, byte[] opus) {
    public static final int MAX_OPUS_BYTES = 4096;
    public enum Kind { AUDIO, END }

    public LiveVoiceFrame {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(opus, "opus");
        if (sequence < 0) throw new IllegalArgumentException("sequence must be nonnegative");
        if (!Double.isFinite(distance) || distance <= 0) {
            throw new IllegalArgumentException("distance must be finite and positive");
        }
        if ((kind == Kind.AUDIO && (opus.length == 0 || opus.length > MAX_OPUS_BYTES))
                || (kind == Kind.END && opus.length != 0)) {
            throw new IllegalArgumentException("invalid audio payload size");
        }
        opus = opus.clone();
    }

    public LiveVoiceFrame(UUID playerId, UUID sessionId, long sequence, double distance, byte[] opus) {
        this(playerId, sessionId, sequence, distance, Kind.AUDIO, opus);
    }

    public static LiveVoiceFrame end(UUID playerId, UUID sessionId, long sequence, double distance) {
        return new LiveVoiceFrame(playerId, sessionId, sequence, distance, Kind.END, new byte[0]);
    }

    @Override public byte[] opus() { return opus.clone(); }
}
