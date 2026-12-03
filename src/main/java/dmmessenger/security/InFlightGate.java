package dmmessenger.security;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** Deduplicates requests and bounds work that is awaiting asynchronous completion. */
public final class InFlightGate {
    private final Map<UUID, Set<Long>> active = new HashMap<>();
    private int total;
    public synchronized Lease acquire(UUID player, long id, int perPlayer, int global) {
        Set<Long> ids = active.get(player);
        if (total >= global || (ids != null && (ids.size() >= perPlayer || ids.contains(id)))) return null;
        if (ids == null) { ids = new HashSet<>(); active.put(player, ids); }
        ids.add(id); total++;
        return new Lease(player, id);
    }
    public final class Lease implements AutoCloseable {
        private final UUID player;
        private final long id;
        private final AtomicBoolean closed = new AtomicBoolean();
        private Lease(UUID player, long id) { this.player = player; this.id = id; }
        @Override public void close() {
            if (!closed.compareAndSet(false, true)) return;
            synchronized (InFlightGate.this) {
                Set<Long> ids = active.get(player);
                if (ids != null && ids.remove(id)) { total--; if (ids.isEmpty()) active.remove(player); }
            }
        }
    }
}
