package dmmessenger.voice;

import dmmessenger.voice.call.VoiceConversation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** One proximity policy and one active transport registration per player. No codecs or game APIs. */
public final class LiveVoiceHub {
    public record Source(LiveVoiceSession session, String name, UUID sourceId) {
        public Source {
            Objects.requireNonNull(session, "session");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(sourceId, "sourceId");
        }
    }

    /** An immutable candidate delivery; adapters revalidate it on their bounded network worker. */
    public static final class Delivery {
        private final LiveVoiceRouter.Route route;
        private final LiveVoiceSession recipient;
        private final Source source;
        private final Endpoint sender, target;

        private Delivery(LiveVoiceRouter.Route route, LiveVoiceSession recipient, Endpoint sender, Endpoint target) {
            this.route = route;
            this.recipient = recipient;
            this.source = sender.source();
            this.sender = sender;
            this.target = target;
        }

        public LiveVoiceRouter.Route route() { return route; }
        public LiveVoiceFrame frame() { return route.frame(); }
        public LiveVoiceSession recipient() { return recipient; }
        public Source source() { return source; }
    }

    private static final class Endpoint {
        final Object owner;
        final String name;
        final UUID sourceId;
        final Consumer<Delivery> receiver;
        LiveVoiceSession transportPolicy;
        LiveVoiceSession session;

        Endpoint(Object owner, LiveVoiceSession session, String name, UUID sourceId, Consumer<Delivery> receiver) {
            this.owner = owner;
            this.session = session;
            this.transportPolicy = session;
            this.name = name;
            this.sourceId = sourceId;
            this.receiver = receiver;
        }

        Source source() { return new Source(session, name, sourceId); }
    }

    private final LiveVoiceRouter router;
    private final Map<UUID, Endpoint> endpoints = new HashMap<>();
    private Map<UUID, LiveVoiceSession> gamePlayers;

    public LiveVoiceHub(double maxDistance) { this(maxDistance, false); }
    public LiveVoiceHub(double maxDistance, boolean callsAcrossWorlds) {
        router = new LiveVoiceRouter(maxDistance, callsAcrossWorlds);
    }
    public double maxDistance() { return router.maxDistance(); }

    /** Called with an accepted, authoritative call snapshot; unused until calls are negotiated. */
    public synchronized void publishConversations(Collection<VoiceConversation> conversations) {
        router.publishConversations(conversations);
    }
    public synchronized UUID audioScope(UUID conversationId) { return router.audioScope(conversationId); }
    public synchronized UUID deliveryScope(Delivery delivery) {
        return router.deliveryScope(delivery.route(), delivery.recipient().playerId());
    }
    public synchronized UUID audioScopeForPlayer(UUID playerId, UUID sessionId) {
        return router.audioScopeForPlayer(playerId, sessionId);
    }

    /** Publish the full platform snapshot before either transport worker processes more input/output. */
    public synchronized void publishPlayers(Collection<LiveVoiceSession> players) {
        Map<UUID, LiveVoiceSession> next = new HashMap<>();
        for (LiveVoiceSession session : players) next.put(session.playerId(), session);
        gamePlayers = Map.copyOf(next);
        var iterator = endpoints.entrySet().iterator();
        while (iterator.hasNext()) {
            Endpoint endpoint = iterator.next().getValue();
            LiveVoiceSession effective = effective(endpoint.transportPolicy);
            if (effective == null) {
                iterator.remove();
                router.disconnect(endpoint.session.playerId(), endpoint.session.sessionId());
            } else {
                endpoint.session = effective;
                router.update(effective);
            }
        }
    }

    /** A fresh registration invalidates queued audio even if its game session/source ID was reused. */
    public synchronized void register(Object owner, LiveVoiceSession session, String name, UUID sourceId,
                                      Consumer<Delivery> receiver) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(receiver, "receiver");
        LiveVoiceSession effective = effective(session);
        if (effective == null) return;
        Endpoint endpoint = new Endpoint(owner, session, name, sourceId, receiver);
        endpoint.session = effective;
        endpoints.put(session.playerId(), endpoint);
        router.connect(effective);
    }

    public synchronized boolean update(Object owner, LiveVoiceSession session) {
        Objects.requireNonNull(session, "session");
        Endpoint endpoint = owned(owner, session.playerId(), session.sessionId());
        LiveVoiceSession effective = effective(session);
        if (endpoint == null || effective == null || !router.update(effective)) return false;
        endpoint.transportPolicy = session;
        endpoint.session = effective;
        return true;
    }

    public synchronized boolean disconnect(Object owner, UUID playerId, UUID sessionId) {
        if (owned(owner, playerId, sessionId) == null) return false;
        endpoints.remove(playerId);
        return router.disconnect(playerId, sessionId);
    }

    /** Returns the number of candidate worker deliveries, not the number of network sends. */
    public int send(Object owner, LiveVoiceFrame frame) {
        Objects.requireNonNull(frame, "frame");
        List<Delivery> deliveries = new ArrayList<>();
        synchronized (this) {
            Endpoint sender = owned(owner, frame.playerId(), frame.sessionId());
            if (sender == null) return 0;
            LiveVoiceRouter.Route route = router.route(frame);
            for (LiveVoiceSession recipient : route.recipients()) {
                Endpoint target = endpoints.get(recipient.playerId());
                if (target != null) deliveries.add(new Delivery(route, recipient, sender, target));
            }
        }
        // A transport callback may only queue work; never hold the hub lock while calling another worker.
        for (Delivery delivery : deliveries) {
            if (canDeliver(delivery.target.owner, delivery)) delivery.target.receiver.accept(delivery);
        }
        return deliveries.size();
    }

    public synchronized boolean canDeliver(Object recipientOwner, Delivery delivery) {
        Objects.requireNonNull(delivery, "delivery");
        Endpoint sender = endpoints.get(delivery.frame().playerId());
        Endpoint target = endpoints.get(delivery.recipient.playerId());
        return sender == delivery.sender && target == delivery.target && target.owner == recipientOwner
                && router.canDeliver(delivery.route, delivery.recipient);
    }

    public synchronized Source source(UUID sourceId) {
        return endpoints.values().stream().filter(endpoint -> endpoint.sourceId.equals(sourceId))
                .findFirst().map(Endpoint::source).orElse(null);
    }

    public synchronized Source sourceForPlayer(UUID playerId) {
        Endpoint endpoint = endpoints.get(playerId);
        return endpoint == null ? null : endpoint.source();
    }

    /** Metadata is available only to the same current audience that could hear this source. */
    public synchronized Source audibleSource(Object recipientOwner, UUID sourceId) {
        Endpoint sender = endpoints.values().stream().filter(endpoint -> endpoint.sourceId.equals(sourceId)).findFirst().orElse(null);
        if (sender == null) return null;
        LiveVoiceSession session = sender.session;
        LiveVoiceRouter.Route route = router.route(LiveVoiceFrame.end(session.playerId(), session.sessionId(), 0, router.maxDistance()));
        for (LiveVoiceSession recipient : route.recipients()) {
            Endpoint target = endpoints.get(recipient.playerId());
            if (target != null && target.owner == recipientOwner && router.canDeliver(route, recipient)) return sender.source();
        }
        return null;
    }

    public synchronized List<Source> sources() { return endpoints.values().stream().map(Endpoint::source).toList(); }

    private Endpoint owned(Object owner, UUID playerId, UUID sessionId) {
        Endpoint endpoint = endpoints.get(playerId);
        return endpoint != null && endpoint.owner == owner && endpoint.session.sessionId().equals(sessionId) ? endpoint : null;
    }

    private LiveVoiceSession effective(LiveVoiceSession transport) {
        if (gamePlayers == null) return transport;
        LiveVoiceSession game = gamePlayers.get(transport.playerId());
        if (game == null || !game.sessionId().equals(transport.sessionId())) return null;
        return new LiveVoiceSession(game.playerId(), game.sessionId(), game.world(), game.x(), game.y(), game.z(),
                game.canSend() && transport.canSend(), game.canReceive() && transport.canReceive(),
                game.muted() || transport.muted(), game.deafened() || transport.deafened());
    }
}
