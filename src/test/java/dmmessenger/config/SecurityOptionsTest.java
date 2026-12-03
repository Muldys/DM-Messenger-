package dmmessenger.config;

import dmmessenger.security.RequestGuard;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class SecurityOptionsTest {
    @Test void missingFieldsUseDefaultsAndOverridesAreIndependent() {
        assertEquals(SecurityOptions.DEFAULTS, SecurityOptions.parse(Map.of()));
        var options = SecurityOptions.parse(Map.of("rate_limits", Map.of("chat",
                Map.of("player_burst", 2, "player_per_second", .5, "server_burst", 20, "server_per_second", 10))));
        assertEquals(new SecurityOptions.Budget(true, 2, .5, 20, 10), options.rateLimits().get("chat"));
        assertEquals(SecurityOptions.DEFAULTS.rateLimits().get("group_create"), options.rateLimits().get("group_create"));
    }
    @Test void reloadChangesBudgetsWithoutResettingAlreadyUsedTokens() {
        AtomicLong time = new AtomicLong();
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, time::get);
        UUID id = UUID.randomUUID();
        for (int i = 0; i < 5; i++) assertTrue(guard.allow(id, RequestGuard.Action.CHAT));
        var custom = SecurityOptions.parse(Map.of("rate_limits", Map.of("chat",
                Map.of("player_burst", 2, "player_per_second", .5))));
        guard.configure(custom);
        assertFalse(guard.allow(id, RequestGuard.Action.CHAT));
        time.addAndGet(2_000_000_000L);
        assertTrue(guard.allow(id, RequestGuard.Action.CHAT));
        assertFalse(guard.allow(id, RequestGuard.Action.CHAT));
    }
    @Test void bucketAndGlobalSwitchesCanDisableTokenAccounting() {
        var disabledBucket = SecurityOptions.parse(Map.of("rate_limits", Map.of("group_create", Map.of("enabled", false))));
        RequestGuard guard = new RequestGuard(disabledBucket, () -> 0L);
        UUID id = UUID.randomUUID();
        for (int i = 0; i < 100; i++) assertTrue(guard.allow(id, RequestGuard.Action.GROUP_CREATE));
        assertTrue(guard.allow(id, RequestGuard.Action.HELLO));
        assertTrue(guard.allow(id, RequestGuard.Action.HELLO));
        assertFalse(guard.allow(id, RequestGuard.Action.HELLO));
        guard.configure(SecurityOptions.parse(Map.of("rate_limits_enabled", false)));
        for (int i = 0; i < 100; i++) assertTrue(guard.allow(id, RequestGuard.Action.HELLO));
    }
    @Test void timersAndZeroVoiceCooldownAreConfigurable() {
        AtomicLong time = new AtomicLong();
        var options = SecurityOptions.parse(Map.of("timing", Map.of("warning_interval_seconds", 2,
                "minimum_voice_cooldown_seconds", 0, "state_ttl_seconds", 30, "cleanup_interval_seconds", 1)));
        RequestGuard guard = new RequestGuard(options, time::get);
        UUID id = UUID.randomUUID();
        assertTrue(guard.reserveVoice(id, 0));
        assertTrue(guard.reserveVoice(id, 0));
        assertTrue(guard.shouldNotify(id));
        assertFalse(guard.shouldNotify(id));
        time.addAndGet(2_000_000_000L);
        assertTrue(guard.shouldNotify(id));
        time.addAndGet(31_000_000_000L);
        assertTrue(guard.allow(UUID.randomUUID(), RequestGuard.Action.READ));
        assertEquals(1, guard.trackedPlayers());
    }
    @Test void rejectsNonFiniteUnknownAndOutOfProtocolSettings() {
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("rate_limits", Map.of("unknown", Map.of()))));
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("limits", Map.of("max_voice_bytes", 1048577))));
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("queues", Map.of("file_queue_capacity", 0))));
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("passwords", Map.of("iterations", 10))));
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("rate_limits", Map.of("chat", Map.of("player_per_second", Double.NaN)))));
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("rate_limits", Map.of("chat", Map.of("player_burst", Double.POSITIVE_INFINITY)))));
    }
}
