package dmmessenger.voice;

import dmmessenger.voice.call.VoiceConversation;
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

    public record Route(LiveVoiceFrame frame, List<LiveVoiceSession> recipients, Denial denial,
                        UUID conversationId, long audienceRevision) {
        public Route(LiveVoiceFrame frame, List<LiveVoiceSession> recipients, Denial denial) {
            this(frame, recipients, denial, null, 0);
        }
        public Route {
            Objects.requireNonNull(frame, "frame");
            recipients = List.copyOf(recipients);
            Objects.requireNonNull(denial, "denial");
        }
    }

    private final double maxDistance;
    private final boolean callsAcrossWorlds;
    private final AtomicReference<Map<UUID, LiveVoiceSession>> sessions = new AtomicReference<>(Map.of());
    private record Audience(Map<UUID, VoiceConversation> memberships, long revision,
                            Map<UUID, VoiceConversation> conversations, Map<UUID, UUID> scopes) { }
    private final AtomicReference<Audience> audience = new AtomicReference<>(new Audience(Map.of(), 0, Map.of(), Map.of()));

    public LiveVoiceRouter(double maxDistance) {
        this(maxDistance, false);
    }

    public LiveVoiceRouter(double maxDistance, boolean callsAcrossWorlds) {
        if (!Double.isFinite(maxDistance) || maxDistance <= 0) {
            throw new IllegalArgumentException("maxDistance must be finite and positive");
        }
        this.maxDistance = maxDistance;
        this.callsAcrossWorlds = callsAcrossWorlds;
    }

    public double maxDistance() { return maxDistance; }
    public Map<UUID, LiveVoiceSession> snapshot() { return sessions.get(); }

    /** Only accepted conversations belong here; invitations never create an audio audience. */
    public void publishConversations(Collection<VoiceConversation> conversations) {
        Map<UUID, VoiceConversation> byPlayer = new HashMap<>();
        Map<UUID, VoiceConversation> byId = new HashMap<>();
        var ids = new java.util.HashSet<UUID>();
        for (var conversation : conversations) {
            if (!ids.add(conversation.id())) throw new IllegalArgumentException("Duplicate conversation ID");
            byId.put(conversation.id(), conversation);
            for (UUID player : conversation.participants().keySet()) {
                if (byPlayer.putIfAbsent(player, conversation) != null)
                    throw new IllegalArgumentException("Player belongs to multiple voice conversations");
            }
        }
        var stable = Map.copyOf(byPlayer);
        audience.updateAndGet(previous -> {
            if (previous.memberships().equals(stable)) return previous;
            var scopes = new HashMap<UUID, UUID>();
            byId.forEach((id, conversation) -> scopes.put(id, conversation.equals(previous.conversations().get(id))
                    ? previous.scopes().get(id) : UUID.randomUUID()));
            return new Audience(stable, previous.revision() + 1, Map.copyOf(byId), Map.copyOf(scopes));
        });
    }

    public UUID audioScope(UUID conversationId) { return audience.get().scopes().get(conversationId); }
    public UUID deliveryScope(Route route, UUID listenerId) {
        var current = audience.get();
        var from = current.memberships().get(route.frame().playerId());
        var to = current.memberships().get(listenerId);
        return from != null && to != null && from.id().equals(to.id()) ? current.scopes().get(from.id()) : null;
    }
    public UUID audioScopeForPlayer(UUID playerId, UUID sessionId) {
        var current = audience.get(); var conversation = current.memberships().get(playerId);
        if (conversation == null) return null;
        var participant = conversation.participants().get(playerId);
        return participant != null && participant.sessionId().equals(sessionId) ? current.scopes().get(conversation.id()) : null;
    }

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

    public void clear() { sessions.set(Map.of()); publishConversations(List.of()); }

    public Route route(LiveVoiceFrame frame) {
        Objects.requireNonNull(frame, "frame");
        Map<UUID, LiveVoiceSession> current = sessions.get();
        Audience selected = audience.get();
        LiveVoiceSession sender = current.get(frame.playerId());
        VoiceConversation conversation = selected.memberships().get(frame.playerId());
        UUID conversationId = conversation == null ? null : conversation.id();
        if (!sameSession(sender, frame.sessionId()) || !currentMember(sender, conversation))
            return new Route(frame, List.of(), Denial.STALE_SESSION, conversationId, selected.revision());
        if (!sender.transmittingAllowed() || conversation != null && !conversation.participants().get(sender.playerId()).canSend())
            return new Route(frame, List.of(), Denial.SEND_DENIED, conversationId, selected.revision());
        double radius = Math.min(maxDistance, frame.distance());
        return new Route(frame, current.values().stream()
                .filter(recipient -> audible(sender, recipient, radius, selected)).toList(),
                Denial.NONE, conversationId, selected.revision());
    }

    /** Revalidates old candidate routes after movement, permission changes and reconnects. */
    public boolean canDeliver(Route route, LiveVoiceSession recipient) {
        Objects.requireNonNull(route, "route");
        Objects.requireNonNull(recipient, "recipient");
        if (route.denial() != Denial.NONE || route.recipients().stream().noneMatch(candidate ->
                candidate.playerId().equals(recipient.playerId())
                        && candidate.sessionId().equals(recipient.sessionId()))) return false;
        Map<UUID, LiveVoiceSession> current = sessions.get();
        Audience selected = audience.get();
        if (route.audienceRevision() != selected.revision()) return false;
        VoiceConversation conversation = selected.memberships().get(route.frame().playerId());
        if (!Objects.equals(route.conversationId(), conversation == null ? null : conversation.id())) return false;
        LiveVoiceFrame frame = route.frame();
        LiveVoiceSession sender = current.get(frame.playerId());
        LiveVoiceSession listener = current.get(recipient.playerId());
        return sameSession(sender, frame.sessionId()) && sameSession(listener, recipient.sessionId())
                && sender.transmittingAllowed()
                && audible(sender, listener, Math.min(maxDistance, frame.distance()), selected);
    }

    private boolean audible(LiveVoiceSession sender, LiveVoiceSession listener, double radius, Audience selected) {
        if (sender.playerId().equals(listener.playerId()) || !listener.receivingAllowed()) return false;
        VoiceConversation from = selected.memberships().get(sender.playerId());
        VoiceConversation to = selected.memberships().get(listener.playerId());
        if (from != null || to != null) {
            if (!currentMember(sender, from) || !currentMember(listener, to)) return false;
            if (from != null && to != null && from.id().equals(to.id())) return from.participants().get(sender.playerId()).canSend()
                    && to.participants().get(listener.playerId()).canReceive()
                    && (callsAcrossWorlds || sender.world().equals(listener.world()));
            if (from != null && (from.kind() != VoiceConversation.Kind.GROUP || !from.voiceMode().broadcastsProximity()
                    || !from.participants().get(sender.playerId()).canSend())) return false;
            if (to != null && (to.kind() != VoiceConversation.Kind.GROUP || !to.voiceMode().hearsProximity()
                    || !to.participants().get(listener.playerId()).canReceive())) return false;
        }
        if (!sender.world().equals(listener.world())) return false;
        // hypot avoids overflow for finite but extremely large positions/radii.
        return Math.hypot(Math.hypot(sender.x() - listener.x(), sender.y() - listener.y()),
                sender.z() - listener.z()) <= radius;
    }

    private static boolean currentMember(LiveVoiceSession session, VoiceConversation conversation) {
        if (session == null) return false;
        if (conversation == null) return true;
        var participant = conversation.participants().get(session.playerId());
        return participant != null && participant.sessionId().equals(session.sessionId());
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
