package dmmessenger.security;

import dmmessenger.config.SecurityOptions;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RepeatTextGuardTest {
    @Test void defaultWindowAllowsTheSameTextAgainAfterExactlyOneSecond() {
        AtomicLong time = new AtomicLong();
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, time::get);
        UUID sender = new UUID(0, 1);
        assertTrue(guard.allowText(sender, "same"));
        time.set(SECONDS.toNanos(1) - 1);
        assertFalse(guard.allowText(sender, "SAME"));
        time.set(SECONDS.toNanos(1));
        assertTrue(guard.allowText(sender, "same"));
    }
    @Test void comparesVisibleTextAcrossFormattingCaseWhitespaceAndEmojiVariants() {
        RequestGuard guard = new RequestGuard(SecurityOptions.DEFAULTS, () -> 0L);
        UUID sender = new UUID(0, 1);
        assertTrue(guard.allowText(sender, "  &#123456Hello &lWORLD :smile:  "));
        assertFalse(guard.allowText(sender, "<gradient:#FF0000:#0000FF>hello\u00A0world \u263A\uFE0F</gradient>"));
        assertFalse(guard.allowText(sender, "he\u200Bllo world \u263A"));
        assertTrue(guard.allowText(sender, "hello world :sad:"));
        assertTrue(guard.allowText(sender, "hello <unknown>world :smile:"));
        assertTrue(guard.allowText(sender, "&a"));
        assertFalse(guard.allowText(sender, "&b"));
        assertTrue(guard.allowText(new UUID(0, 2), "hello world :smile:"));
    }

    @Test void reloadKeepsHistoryAcrossSessionsAndRejectionsDoNotExtendTheWindow() {
        AtomicLong time = new AtomicLong();
        SecurityOptions tenSeconds = SecurityOptions.parse(Map.of("repeat_text", Map.of("window_seconds", 10)));
        RequestGuard guard = new RequestGuard(tenSeconds, time::get);
        UUID sender = new UUID(0, 1);
        assertTrue(guard.allowText(sender, "yes"));
        time.set(SECONDS.toNanos(2));
        guard.configure(SecurityOptions.parse(Map.of("rate_limits_enabled", false, "repeat_text", Map.of("window_seconds", 10))));
        assertFalse(guard.allowText(new UUID(0, 1), "YES"));

        guard.configure(SecurityOptions.parse(Map.of("repeat_text", Map.of("enabled", false, "window_seconds", 10))));
        assertTrue(guard.allowText(sender, "yes"));
        guard.configure(tenSeconds);
        time.set(SECONDS.toNanos(10) - 1);
        assertFalse(guard.allowText(sender, "yes"));
        time.set(SECONDS.toNanos(10));
        assertTrue(guard.allowText(sender, "yes"));
    }

    @Test void countsAllowedCopiesIndividuallyAndTrimsTheOldestAcceptedText() {
        AtomicLong time = new AtomicLong();
        var options = SecurityOptions.parse(Map.of("repeat_text", Map.of("window_seconds", 3,
                "max_recent_messages", 3, "max_identical_messages", 2)));
        RequestGuard guard = new RequestGuard(options, time::get);
        UUID sender = new UUID(0, 1);
        assertTrue(guard.allowText(sender, "same"));
        time.set(SECONDS.toNanos(1));
        assertTrue(guard.allowText(sender, "same"));
        assertFalse(guard.allowText(sender, "same"));
        time.set(SECONDS.toNanos(3));
        assertTrue(guard.allowText(sender, "same"));
        assertFalse(guard.allowText(sender, "same"));
        assertTrue(guard.allowText(sender, "different"));
        assertFalse(guard.allowText(sender, "same"));
        assertTrue(guard.allowText(sender, "also different"));
        assertTrue(guard.allowText(sender, "same"));
    }

    @Test void boundsTrackedSendersAndCleansUpAfterLongerRepeatWindows() {
        AtomicLong time = new AtomicLong();
        var options = SecurityOptions.parse(Map.of("max_tracked_players", 300,
                "timing", Map.of("state_ttl_seconds", 30, "cleanup_interval_seconds", 1),
                "repeat_text", Map.of("window_seconds", 40, "max_recent_messages", 3)));
        RequestGuard guard = new RequestGuard(options, time::get);
        for (int i = 0; i < 300; i++) {
            UUID sender = new UUID(0, i);
            for (int n = 0; n < 8; n++) assertTrue(guard.allowText(sender, "message " + n));
            assertFalse(guard.allowText(sender, "message 7"));
            assertTrue(guard.allowText(sender, "message 0"));
        }
        UUID newcomer = new UUID(0, 300);
        assertFalse(guard.allowText(newcomer, "message 0"));
        assertEquals(300, guard.trackedPlayers());

        time.set(SECONDS.toNanos(35));
        assertFalse(guard.allowText(newcomer, "new message"));
        assertEquals(300, guard.trackedPlayers());
        assertFalse(guard.allowText(new UUID(0, 0), "message 0"));

        time.set(SECONDS.toNanos(40));
        assertTrue(guard.allowText(newcomer, "new message"));
        assertEquals(2, guard.trackedPlayers());
        assertFalse(guard.allowText(newcomer, "new message"));
    }
}
