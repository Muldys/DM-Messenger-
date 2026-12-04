package dmmessenger.security;

import dmmessenger.config.SecurityOptions;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Counts even rejected payloads before project-specific decoding. UUID penalties survive reconnects. */
public final class PacketIngressGuard {
    private final RequestGuard requests;
    private final Supplier<SecurityOptions> options;
    private final LongSupplier clock;
    private final Map<UUID, Long> blocked = new HashMap<>();
    private long nextCleanup = Long.MIN_VALUE;

    public PacketIngressGuard(RequestGuard requests, Supplier<SecurityOptions> options) {
        this(requests, options, System::nanoTime);
    }

    public PacketIngressGuard(RequestGuard requests, Supplier<SecurityOptions> options, LongSupplier clock) {
        this.requests = requests;
        this.options = options;
        this.clock = clock;
    }

    public synchronized boolean allow(UUID player, int bytes) {
        if (player == null || bytes < 0) return false;
        long now = clock.getAsLong();
        SecurityOptions config = options.get();
        cleanup(now);
        // Disabled limits do not leave a previously penalized connection blocked after reload.
        if (!config.rateLimitsEnabled() || !config.rateLimits().get("malformed").enabled()
                || config.transport().malformedPenaltySeconds() == 0) blocked.remove(player);
        if (now < blocked.getOrDefault(player, Long.MIN_VALUE)) return false;
        return requests.allow(player, RequestGuard.Action.PACKET)
                && requests.allow(player, RequestGuard.Action.PACKET_BYTES, Math.max(1, bytes));
    }

    public synchronized void malformed(UUID player) {
        if (player == null) return;
        long now = clock.getAsLong();
        cleanup(now);
        if (requests.allow(player, RequestGuard.Action.MALFORMED)) return;
        SecurityOptions config = options.get();
        int seconds = config.transport().malformedPenaltySeconds();
        if (seconds == 0 || !config.rateLimitsEnabled() || !config.rateLimits().get("malformed").enabled()) return;
        if (blocked.containsKey(player) || blocked.size() < config.maxTrackedPlayers())
            blocked.put(player, now + seconds * 1_000_000_000L);
    }

    private void cleanup(long now) {
        if (now < nextCleanup) return;
        blocked.values().removeIf(until -> now >= until);
        nextCleanup = now + 1_000_000_000L;
    }

    public synchronized int blockedPlayers() { return blocked.size(); }
}
