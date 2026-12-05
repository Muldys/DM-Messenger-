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

    @Test void transportSettingsHaveIndependentDefaultsAndBounds() {
        assertEquals(new SecurityOptions.Transport(8_388_608, 5, 5), SecurityOptions.DEFAULTS.transport());
        var options = SecurityOptions.parse(Map.of("transport", Map.of(
                "assembly_quota_bytes", 1_049_600, "assembly_timeout_seconds", 120, "malformed_penalty_seconds", 0)));
        assertEquals(new SecurityOptions.Transport(1_049_600, 120, 0), options.transport());
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("transport", Map.of("assembly_quota_bytes", 1_049_599))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("transport", Map.of("assembly_quota_bytes", 268_435_457))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("transport", Map.of("assembly_timeout_seconds", 0))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("transport", Map.of("malformed_penalty_seconds", 301))));
    }

    @Test void repeatTextSettingsHaveIndependentDefaultsAndBounds() {
        assertEquals(new SecurityOptions.RepeatText(true, 1, 1, 5), SecurityOptions.parse(Map.of()).repeatText());
        var options = SecurityOptions.parse(Map.of("repeat_text", Map.of("enabled", false, "window_seconds", 300,
                "max_identical_messages", 2, "max_recent_messages", 32)));
        assertEquals(new SecurityOptions.RepeatText(false, 300, 2, 32), options.repeatText());
        assertEquals(SecurityOptions.RepeatText.DEFAULTS,
                SecurityOptions.parse(Map.of("rate_limits_enabled", false)).repeatText());
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("repeat_text", Map.of("enabled", "false"))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("repeat_text", Map.of("window_seconds", 0))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("repeat_text", Map.of("max_recent_messages", 33))));
        assertThrows(ConfigException.class, () -> SecurityOptions.parse(Map.of("repeat_text",
                Map.of("max_recent_messages", 2, "max_identical_messages", 3))));
    }

    @Test void nativeChatQueueSettingsHaveIndependentDefaultsAndBounds() {
        assertEquals(new SecurityOptions.NativeChat(256, 8, 32), SecurityOptions.parse(Map.of()).nativeChat());
        var maximums = SecurityOptions.parse(Map.of("native_chat", Map.of("queue_capacity", 4096,
                "per_player_pending", 128, "messages_per_tick", 256)));
        assertEquals(new SecurityOptions.NativeChat(4096, 128, 256), maximums.nativeChat());
        var minimums = SecurityOptions.parse(Map.of("native_chat", Map.of("queue_capacity", 16,
                "per_player_pending", 1, "messages_per_tick", 1)));
        assertEquals(new SecurityOptions.NativeChat(16, 1, 1), minimums.nativeChat());
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("queue_capacity", 15))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("queue_capacity", 4097))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("per_player_pending", 0))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("per_player_pending", 129))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("queue_capacity", 16, "per_player_pending", 17))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("messages_per_tick", 0))));
        assertThrows(ConfigException.class,
                () -> SecurityOptions.parse(Map.of("native_chat", Map.of("messages_per_tick", 257))));
    }

    @Test void reloadCanTuneAndDisableTransportBudgetsWithoutResettingTokens() {
        AtomicLong time = new AtomicLong();
        var tuned = SecurityOptions.parse(Map.of("player_budget_percent", 50, "server_budget_percent", 50,
                "rate_limits", Map.of("packet", Map.of("player_burst", 4, "player_per_second", 2, "server_burst", 4),
                        "packet_bytes", Map.of("enabled", false))));
        RequestGuard guard = new RequestGuard(tuned, time::get);
        UUID id = UUID.randomUUID();
        assertTrue(guard.allow(id, RequestGuard.Action.PACKET));
        assertTrue(guard.allow(id, RequestGuard.Action.PACKET));
        assertFalse(guard.allow(id, RequestGuard.Action.PACKET));
        assertFalse(guard.allow(UUID.randomUUID(), RequestGuard.Action.PACKET));
        assertTrue(guard.allow(id, RequestGuard.Action.PACKET_BYTES, 2_097_153));
        guard.configure(SecurityOptions.parse(Map.of("rate_limits_enabled", false)));
        assertTrue(guard.allow(id, RequestGuard.Action.PACKET));
        guard.configure(tuned);
        assertFalse(guard.allow(id, RequestGuard.Action.PACKET));
        time.addAndGet(1_000_000_000L);
        assertTrue(guard.allow(id, RequestGuard.Action.PACKET));
        assertFalse(guard.allow(id, RequestGuard.Action.PACKET));
    }
}
