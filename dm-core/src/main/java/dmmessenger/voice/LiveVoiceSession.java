package dmmessenger.voice;

import java.util.Objects;
import java.util.UUID;

/** A server-owned, immutable view of one authenticated voice connection. */
public record LiveVoiceSession(UUID playerId, UUID sessionId, String world,
                               double x, double y, double z,
                               boolean canSend, boolean canReceive, boolean muted, boolean deafened) {
    public LiveVoiceSession {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(world, "world");
        if (world.isBlank()) throw new IllegalArgumentException("world must not be blank");
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            throw new IllegalArgumentException("position must be finite");
        }
    }

    public boolean transmittingAllowed() { return canSend && !muted; }
    public boolean receivingAllowed() { return canReceive && !deafened; }
}
