package dmmessenger.voice;

import java.util.HashMap;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Transport-independent proximity policy. Adapters authenticate the frame's player/session,
 * enforce their sequence rules and apply bounded network queues. No audio is stored here.
 * Session IDs must be fresh for every connection. A route is only a candidate audience:
 * dispatchers must call canDeliver immediately before sending, and discard queued frames
 * on disconnect. Session lifecycle and actual network writes must be ordered by the adapter.
 */
public final class LiveVoiceRouter {
    public enum Denial { NONE, STALE_SESSION, SEND_DENIED }

    public record Route(LiveVoiceFrame frame, List<LiveVoiceSession> recipients, Denial denial) {
        public Route {
            Objects.requireNonNull(frame, "frame");
            recipients = List.copyOf(recipients);
            Objects.requireNonNull(denial, "denial");
        }
    }

    private final double maxDistance;
    private final AtomicReference<Map<UUID, LiveVoiceSession>> sessions = new AtomicReference<>(Map.of());

    public LiveVoiceRouter(double maxDistance) {
        if (!Double.isFinite(maxDistance) || maxDistance <= 0) {
            throw new IllegalArgumentException("maxDistance must be finite and positive");
        }
        this.maxDistance = maxDistance;
    }

    public double maxDistance() { return maxDistance; }
    public Map<UUID, LiveVoiceSession> snapshot() { return sessions.get(); }

    /** Replaces any previous voice connection for this player. */
    public void connect(LiveVoiceSession session) {
        Objects.requireNonNull(session, "session");
        sessions.updateAndGet(current -> replaced(current, session));
    }

    /** An update from an old connection cannot overwrite a reconnect. */
    public boolean update(LiveVoiceSession session) {
        Objects.requireNonNull(session, "session");
        while (true) {
            Map<UUID, LiveVoiceSession> current = sessions.get();
            LiveVoiceSession previous = current.get(session.playerId());
            if (!sameSession(previous, session.sessionId())) return false;
            if (previous.equals(session)) return true;
            if (sessions.compareAndSet(current, replaced(current, session))) return true;
        }
    }

    /** Publishes one game-tick snapshot atomically without copying the map for every player. */
    public void updateAll(Collection<LiveVoiceSession> updates) {
        List<LiveVoiceSession> stable = List.copyOf(updates);
        while (true) {
            Map<UUID, LiveVoiceSession> current = sessions.get();
            Map<UUID, LiveVoiceSession> next = null;
            for (LiveVoiceSession update : stable) {
                LiveVoiceSession previous = current.get(update.playerId());
                if (!sameSession(previous, update.sessionId()) || previous.equals(update)) continue;
                if (next == null) next = new HashMap<>(current);
                next.put(update.playerId(), update);
            }
            if (next == null || sessions.compareAndSet(current, Map.copyOf(next))) return;
        }
    }

    public boolean disconnect(UUID playerId, UUID sessionId) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sessionId, "sessionId");
        while (true) {
            Map<UUID, LiveVoiceSession> current = sessions.get();
            if (!sameSession(current.get(playerId), sessionId)) return false;
            Map<UUID, LiveVoiceSession> next = new HashMap<>(current);
            next.remove(playerId);
            if (sessions.compareAndSet(current, Map.copyOf(next))) return true;
        }
    }

    public void clear() { sessions.set(Map.of()); }

    public Route route(LiveVoiceFrame frame) {
        Objects.requireNonNull(frame, "frame");
        Map<UUID, LiveVoiceSession> current = sessions.get();
        LiveVoiceSession sender = current.get(frame.playerId());
        if (!sameSession(sender, frame.sessionId())) return new Route(frame, List.of(), Denial.STALE_SESSION);
        if (!sender.transmittingAllowed()) return new Route(frame, List.of(), Denial.SEND_DENIED);
        double radius = Math.min(maxDistance, frame.distance());
        return new Route(frame, current.values().stream()
                .filter(recipient -> audible(sender, recipient, radius)).toList(), Denial.NONE);
    }

    /** Revalidates old candidate routes after movement, permission changes and reconnects. */
    public boolean canDeliver(Route route, LiveVoiceSession recipient) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(recipient, "recipient");
        if (route.denial() != Denial.NONE || route.recipients().stream().noneMatch(candidate ->
                candidate.playerId().equals(recipient.playerId())
                        && candidate.sessionId().equals(recipient.sessionId()))) return false;
        Map<UUID, LiveVoiceSession> current = sessions.get();
        LiveVoiceFrame frame = route.frame();
        LiveVoiceSession sender = current.get(frame.playerId());
        LiveVoiceSession listener = current.get(recipient.playerId());
        return sameSession(sender, frame.sessionId()) && sameSession(listener, recipient.sessionId())
                && sender.transmittingAllowed()
                && audible(sender, listener, Math.min(maxDistance, frame.distance()));
    }

    private static boolean audible(LiveVoiceSession sender, LiveVoiceSession listener, double radius) {
        if (sender.playerId().equals(listener.playerId()) || !listener.receivingAllowed()
                || !sender.world().equals(listener.world())) return false;
        // hypot avoids overflow for finite but extremely large positions/radii.
        return Math.hypot(Math.hypot(sender.x() - listener.x(), sender.y() - listener.y()),
                sender.z() - listener.z()) <= radius;
    }

    private static boolean sameSession(LiveVoiceSession session, UUID sessionId) {
        return session != null && session.sessionId().equals(sessionId);
    }

    private static Map<UUID, LiveVoiceSession> replaced(Map<UUID, LiveVoiceSession> current,
                                                      LiveVoiceSession session) {
        Map<UUID, LiveVoiceSession> next = new HashMap<>(current);
        next.put(session.playerId(), session);
        return Map.copyOf(next);
    }
}
