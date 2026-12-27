package dmmessenger.paper;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** Game-thread inbox for a one-shot request that can precede join/channel registration. */
final class DeferredVoiceHandshake {
    record Request(UUID playerId, Object connection, byte[] payload, int tick) {
        Request { payload = payload.clone(); }
        @Override public byte[] payload() { return payload.clone(); }
    }
    private final Map<UUID, Request> pending = new HashMap<>();
    void offer(UUID playerId, Object connection, byte[] payload, int tick) {
        if (payload.length != 4 || (!pending.containsKey(playerId) && pending.size() >= 1024)) return;
        pending.put(playerId, new Request(playerId, connection, payload, tick));
    }
    void drain(int tick, BiPredicate<UUID, Object> ready, Consumer<Request> receiver) {
        var iterator = pending.values().iterator();
        while (iterator.hasNext()) {
            Request request = iterator.next();
            if (tick - request.tick() >= 200) { iterator.remove(); continue; }
            if (!ready.test(request.playerId(), request.connection())) continue;
            iterator.remove(); receiver.accept(request);
        }
    }
    void remove(UUID player) { pending.remove(player); }
    void clear() { pending.clear(); }
}
