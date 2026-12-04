package dmmessenger.security;

import dmmessenger.config.SecurityOptions;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class PacketIngressGuardTest {
    @Test void perPlayerCountAndByteBudgetsRunBeforeAnyDecodeAndRecover() {
        Fixture f = new Fixture(Map.of("rate_limits", Map.of("packet", budget(2, 1, 100, 100),
                "packet_bytes", budget(8, 4, 100, 100))));
        UUID user = UUID.randomUUID();
        assertTrue(f.ingress.allow(user, 4));
        assertTrue(f.ingress.allow(user, 4));
        assertFalse(f.ingress.allow(user, 1));
        assertTrue(f.ingress.allow(UUID.randomUUID(), 1));
        f.now.set(1_000_000_000L);
        assertTrue(f.ingress.allow(user, 4));
        assertFalse(f.ingress.allow(user, 1));
    }

    @Test void malformedFloodPenalizesOnlySenderAndSameUuidCannotResetItByReconnecting() {
        Fixture f = new Fixture(Map.of("rate_limits", Map.of("malformed", budget(2, 1, 100, 100))));
        UUID user = UUID.randomUUID();
        for (int i = 0; i < 3; i++) {
            assertTrue(f.ingress.allow(user, 1));
            f.ingress.malformed(user);
        }
        assertFalse(f.ingress.allow(UUID.fromString(user.toString()), 1));
        assertTrue(f.ingress.allow(UUID.randomUUID(), 1));
        assertEquals(1, f.ingress.blockedPlayers());
        f.now.set(5_000_000_000L);
        assertTrue(f.ingress.allow(user, 1));
        assertEquals(0, f.ingress.blockedPlayers());
    }

    @Test void disablingMalformedOrAllLimitsOnReloadUnblocksImmediately() {
        for (boolean disableAll : new boolean[]{true, false}) {
            Fixture f = new Fixture(Map.of());
            UUID user = UUID.randomUUID();
            for (int i = 0; i < 9; i++) f.ingress.malformed(user);
            assertFalse(f.ingress.allow(user, 1));
            f.reload(disableAll ? Map.of("rate_limits_enabled", false)
                    : Map.of("rate_limits", Map.of("malformed", Map.of("enabled", false))));
            assertTrue(f.ingress.allow(user, 1));
            assertEquals(0, f.ingress.blockedPlayers());
        }
    }

    @Test void globalPacketBudgetBoundsCoordinatedThreeHundredPlayerBurst() {
        Fixture f = new Fixture(Map.of("rate_limits", Map.of("packet", budget(10, 10, 200, 200))));
        int accepted = 0;
        for (int i = 0; i < 300; i++) if (f.ingress.allow(new UUID(0, i), 1)) accepted++;
        assertEquals(200, accepted);
        assertEquals(300, f.requests.trackedPlayers());
        f.now.set(1_000_000_000L);
        assertTrue(f.ingress.allow(new UUID(0, 0), 1));
    }

    @Test void penaltyAndRequestStateStayBoundedForManyDistinctIds() {
        Fixture f = new Fixture(Map.of("max_tracked_players", 8,
                "rate_limits", Map.of("malformed", budget(1, 1, 1000, 1000))));
        for (int i = 0; i < 300; i++) {
            UUID user = new UUID(0, i);
            f.ingress.malformed(user);
            f.ingress.malformed(user);
        }
        assertEquals(8, f.requests.trackedPlayers());
        assertEquals(8, f.ingress.blockedPlayers());
        assertFalse(f.ingress.allow(null, 1));
        assertFalse(f.ingress.allow(UUID.randomUUID(), -1));
    }

    private static Map<String, Object> budget(int localBurst, int localRate, int serverBurst, int serverRate) {
        return Map.of("player_burst", localBurst, "player_per_second", localRate,
                "server_burst", serverBurst, "server_per_second", serverRate);
    }

    private static class Fixture {
        final AtomicLong now = new AtomicLong();
        final AtomicReference<SecurityOptions> options = new AtomicReference<>();
        final RequestGuard requests;
        final PacketIngressGuard ingress;
        Fixture(Map<String, Object> raw) {
            options.set(SecurityOptions.parse(raw));
            requests = new RequestGuard(options.get(), now::get);
            ingress = new PacketIngressGuard(requests, options::get, now::get);
        }
        void reload(Map<String, Object> raw) { options.set(SecurityOptions.parse(raw)); requests.configure(options.get()); }
    }
}
