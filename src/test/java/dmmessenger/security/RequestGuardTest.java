package dmmessenger.security;

import dmmessenger.config.SecurityOptions;
import org.junit.jupiter.api.Test;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import static dmmessenger.security.RequestGuard.Action.*;
import static org.junit.jupiter.api.Assertions.*;

class RequestGuardTest {
    @Test void floodIsBoundedAndOtherPlayersKeepTheirBudget() {
        AtomicLong time = new AtomicLong();
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, time::get);
        UUID abusive = UUID.randomUUID();
        int accepted = 0;
        for (int i = 0; i < 10_000; i++) if (guard.allow(abusive, CHAT)) accepted++;
        assertEquals(5, accepted);
        assertTrue(guard.allow(UUID.randomUUID(), CHAT));
        time.addAndGet(500_000_000L);
        assertTrue(guard.allow(abusive, CHAT));
        assertFalse(guard.allow(abusive, CHAT));
    }
    @Test void voiceReservationIsAtomicAcrossConcurrentRequests() throws Exception {
        AtomicLong time = new AtomicLong(-1_000_000_000L);
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, time::get);
        UUID id = UUID.randomUUID();
        AtomicInteger accepted = new AtomicInteger();
        try (var workers = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 100; i++) workers.submit(() -> {
                if (guard.reserveVoice(id, 5)) accepted.incrementAndGet();
            });
        }
        assertEquals(1, accepted.get());
        // Same UUID after reconnect still shares the cooldown.
        assertFalse(guard.reserveVoice(id, 5));
        time.addAndGet(5_000_000_000L);
        assertTrue(guard.reserveVoice(id, 5));
    }
    @Test void trackedStateHasACapAndExpires() {
        AtomicLong time = new AtomicLong();
        RequestGuard guard = new RequestGuard(new SecurityOptions(100, 100, 2, 2), time::get);
        assertTrue(guard.allow(UUID.randomUUID(), READ));
        assertTrue(guard.allow(UUID.randomUUID(), READ));
        assertFalse(guard.allow(UUID.randomUUID(), READ));
        assertEquals(2, guard.trackedPlayers());
        time.set(601_000_000_000L);
        assertTrue(guard.allow(UUID.randomUUID(), READ));
        assertEquals(1, guard.trackedPlayers());
    }
    @Test void globalAndByteBudgetsStopManyAccounts() {
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, () -> 0L);
        for (int i = 0; i < 20; i++) assertTrue(guard.allow(UUID.randomUUID(), GROUP_CREATE));
        assertFalse(guard.allow(UUID.randomUUID(), GROUP_CREATE));
        UUID id = UUID.randomUUID();
        assertTrue(guard.allow(id, DOWNLOAD_BYTES, 2_097_152));
        assertFalse(guard.allow(id, DOWNLOAD_BYTES, 1));
        assertFalse(guard.allow(id, DOWNLOAD_BYTES, -1));
    }
    @Test void repeatedFailuresCannotFloodWarningMessages() {
        AtomicLong time = new AtomicLong();
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, time::get);
        UUID id = UUID.randomUUID();
        assertTrue(guard.shouldNotify(id));
        for (int i = 0; i < 1000; i++) assertFalse(guard.shouldNotify(id));
        time.addAndGet(5_000_000_000L);
        assertTrue(guard.shouldNotify(id));
    }
    @Test void simulatedTwoHundredPlayersCanChatWhileOneFloods() {
        AtomicLong time = new AtomicLong();
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, time::get);
        UUID[] players = java.util.stream.IntStream.range(0, 200).mapToObj(i -> UUID.randomUUID()).toArray(UUID[]::new);
        UUID abusive = UUID.randomUUID();
        for (int second = 0; second < 30; second++) {
            for (int i = 0; i < 1000; i++) guard.allow(abusive, CHAT);
            // 20 normal messages per second, cycling through 200 players.
            for (int i = 0; i < 20; i++) assertTrue(guard.allow(players[(second * 20 + i) % 200], CHAT));
            time.addAndGet(1_000_000_000L);
        }
    }
}
