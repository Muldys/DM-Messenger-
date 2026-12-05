package dmmessenger.security;

import dmmessenger.config.SecurityOptions;
import dmmessenger.config.SecurityOptions.RepeatText;

import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Bounded token buckets, text history and cooldowns. */
public final class RequestGuard {
    public enum Action {
        HELLO, CHAT, READ, GROUP_WRITE, GROUP_CREATE, PASSWORD_TRY,
        VOICE_UPLOAD, VOICE_DOWNLOAD, UPLOAD_BYTES, DOWNLOAD_BYTES, PACKET, PACKET_BYTES, MALFORMED;
        String key() { return name().toLowerCase(java.util.Locale.ROOT); }
    }
    private final Map<UUID, Player> players = new HashMap<>();
    private final EnumMap<Action, Bucket> global = new EnumMap<>(Action.class);
    private final LongSupplier clock;
    private final MessageDigest textDigest = TextFingerprint.newDigest();
    private long nextCleanup = Long.MIN_VALUE;
    private SecurityOptions options;

    private record RecentText(TextFingerprint fingerprint, long acceptedAt) { }

    private static final class Player {
        final EnumMap<Action, Bucket> buckets = new EnumMap<>(Action.class);
        ArrayDeque<RecentText> recentText;
        long touched, nextVoice = Long.MIN_VALUE, nextNotice = Long.MIN_VALUE;

        void expireText(long now, RepeatText settings) {
            if (recentText == null) return;
            long window = settings.windowSeconds() * 1_000_000_000L;
            while (!recentText.isEmpty() && (recentText.size() > settings.maxRecentMessages()
                    || now - recentText.getFirst().acceptedAt() >= window)) {
                recentText.removeFirst();
            }
            if (recentText.isEmpty()) recentText = null;
        }
    }
    private static final class Bucket {
        double tokens;
        long time;
        Bucket(double tokens, long time) { this.tokens = tokens; this.time = time; }
        boolean take(double cost, double burst, double rate, long now) {
            tokens = Math.min(burst, tokens + Math.max(0, now - time) / 1e9 * rate);
            time = now;
            if (tokens < cost) return false;
            tokens -= cost;
            return true;
        }
    }
    public RequestGuard(SecurityOptions options) { this(options, System::nanoTime); }
    public RequestGuard(SecurityOptions options, LongSupplier clock) { this.options = options; this.clock = clock; }
    public synchronized void configure(SecurityOptions options) {
        if (!this.options.repeatText().equals(options.repeatText())) {
            long now = clock.getAsLong();
            for (Player player : players.values()) {
                player.expireText(now, this.options.repeatText());
                player.expireText(now, options.repeatText());
            }
        }
        this.options = options;
        nextCleanup = Long.MIN_VALUE;
    }
    private Player player(UUID id, long now) {
        if (now >= nextCleanup) {
            players.values().removeIf(p -> {
                p.expireText(now, options.repeatText());
                return now - p.touched >= options.timing().stateTtlSeconds() * 1_000_000_000L
                        && now >= p.nextVoice && p.recentText == null;
            });
            nextCleanup = now + options.timing().cleanupIntervalSeconds() * 1_000_000_000L;
        }
        Player player = players.get(id);
        if (player == null && players.size() < options.maxTrackedPlayers()) {
            player = new Player(); players.put(id, player);
        }
        if (player != null) player.touched = now;
        return player;
    }
    public boolean allow(UUID id, Action action) { return allow(id, action, 1); }
    public synchronized boolean allow(UUID id, Action action, long cost) {
        if (cost <= 0) return false;
        var budget = options.rateLimits().get(action.key());
        if (!options.rateLimitsEnabled() || !budget.enabled()) return true;
        long now = clock.getAsLong();
        Player p = player(id, now);
        if (p == null) return false;
        double scale = options.playerBudgetPercent() / 100D;
        double serverScale = options.serverBudgetPercent() / 100D;
        Bucket local = p.buckets.computeIfAbsent(action, a -> new Bucket(budget.playerBurst() * scale, now));
        if (!local.take(cost, budget.playerBurst() * scale, budget.playerPerSecond() * scale, now)) return false;
        return global.computeIfAbsent(action, a -> new Bucket(budget.serverBurst() * serverScale, now))
                .take(cost, budget.serverBurst() * serverScale, budget.serverPerSecond() * serverScale, now);
    }

    /** Reserves admission once for a validated message, regardless of its destination. */
    public synchronized boolean allowText(UUID id, String message) {
        RepeatText settings = options.repeatText();
        if (!settings.enabled() || message == null || message.length() > InputRules.MAX_TEXT) return true;
        long now = clock.getAsLong();
        Player player = player(id, now);
        if (player == null) return false;
        TextFingerprint fingerprint = TextFingerprint.of(message, textDigest);
        player.expireText(now, settings);
        if (player.recentText == null) player.recentText = new ArrayDeque<>(settings.maxRecentMessages());
        int matches = 0;
        for (RecentText recent : player.recentText) {
            if (recent.fingerprint().equals(fingerprint) && ++matches >= settings.maxIdenticalMessages()) return false;
        }
        if (player.recentText.size() == settings.maxRecentMessages()) player.recentText.removeFirst();
        player.recentText.addLast(new RecentText(fingerprint, now));
        return true;
    }

    /** Reserve synchronously before any future is scheduled; retained across reconnects. */
    public synchronized boolean reserveVoice(UUID id, int cooldownSeconds) {
        long now = clock.getAsLong();
        Player p = player(id, now);
        if (p == null || now < p.nextVoice) return false;
        p.nextVoice = now + Math.max(options.timing().minimumVoiceCooldownSeconds(), cooldownSeconds) * 1_000_000_000L;
        return true;
    }
    public synchronized int trackedPlayers() { return players.size(); }
    public synchronized boolean shouldNotify(UUID id) {
        long now = clock.getAsLong();
        Player p = player(id, now);
        if (p == null || now < p.nextNotice) return false;
        p.nextNotice = now + options.timing().warningIntervalSeconds() * 1_000_000_000L;
        return true;
    }
}
