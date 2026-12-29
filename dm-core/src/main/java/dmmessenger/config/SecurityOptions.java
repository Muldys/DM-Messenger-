package dmmessenger.config;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

public record SecurityOptions(int playerBudgetPercent, int serverBudgetPercent, int maxTrackedPlayers,
        int concurrentDownloads, boolean rateLimitsEnabled, int globalConcurrentDownloads,
        Timing timing, Limits limits, int fileQueueCapacity, PasswordPolicy passwords,
        Map<String, Budget> rateLimits, Transport transport, RepeatText repeatText, NativeChat nativeChat,
        AuthenticationOptions authentication) {
    public record Timing(int stateTtlSeconds, int cleanupIntervalSeconds, int warningIntervalSeconds,
                         int minimumVoiceCooldownSeconds) { }
    public record Limits(int maxTextLength, int maxSearchLength, int maxGroupNameRawLength, int maxVoiceBytes) { }
    public record Budget(boolean enabled, double playerBurst, double playerPerSecond,
                         double serverBurst, double serverPerSecond) { }
    public record Transport(int assemblyQuotaBytes, int assemblyTimeoutSeconds, int malformedPenaltySeconds) {
        public static final Transport DEFAULTS = new Transport(8_388_608, 5, 5);
    }
    public record RepeatText(boolean enabled, int windowSeconds, int maxIdenticalMessages, int maxRecentMessages) {
        public static final RepeatText DEFAULTS = new RepeatText(true, 1, 1, 5);
    }
    public record NativeChat(int queueCapacity, int perPlayerPending, int messagesPerTick) {
        public static final NativeChat DEFAULTS = new NativeChat(256, 8, 32);
    }
    static final Set<String> TRANSPORT_ACTIONS = Set.of("packet", "packet_bytes", "malformed");
    public static final SecurityOptions DEFAULTS = new SecurityOptions(100, 100, 4096, 2);

    public SecurityOptions {
        java.util.Objects.requireNonNull(authentication, "authentication");
        if (!rateLimits.keySet().containsAll(TRANSPORT_ACTIONS)) {
            Map<String, Budget> budgets = new LinkedHashMap<>(rateLimits);
            Map<String, Budget> defaults = defaultBudgets();
            for (String action : TRANSPORT_ACTIONS) budgets.putIfAbsent(action, defaults.get(action));
            rateLimits = budgets;
        }
        rateLimits = Map.copyOf(rateLimits);
    }
    public SecurityOptions(int playerBudgetPercent, int serverBudgetPercent, int maxTrackedPlayers,
            int concurrentDownloads, boolean rateLimitsEnabled, int globalConcurrentDownloads, Timing timing,
            Limits limits, int fileQueueCapacity, PasswordPolicy passwords, Map<String, Budget> rateLimits,
            Transport transport, RepeatText repeatText, NativeChat nativeChat) {
        this(playerBudgetPercent, serverBudgetPercent, maxTrackedPlayers, concurrentDownloads, rateLimitsEnabled,
                globalConcurrentDownloads, timing, limits, fileQueueCapacity, passwords, rateLimits, transport,
                repeatText, nativeChat, AuthenticationOptions.DEFAULTS);
    }
    public SecurityOptions(int playerBudgetPercent, int serverBudgetPercent, int maxTrackedPlayers,
            int concurrentDownloads, boolean rateLimitsEnabled, int globalConcurrentDownloads, Timing timing,
            Limits limits, int fileQueueCapacity, PasswordPolicy passwords, Map<String, Budget> rateLimits,
            Transport transport, RepeatText repeatText) {
        this(playerBudgetPercent, serverBudgetPercent, maxTrackedPlayers, concurrentDownloads, rateLimitsEnabled,
                globalConcurrentDownloads, timing, limits, fileQueueCapacity, passwords, rateLimits, transport,
                repeatText, NativeChat.DEFAULTS);
    }
    public SecurityOptions(int playerBudgetPercent, int serverBudgetPercent, int maxTrackedPlayers,
            int concurrentDownloads, boolean rateLimitsEnabled, int globalConcurrentDownloads, Timing timing,
            Limits limits, int fileQueueCapacity, PasswordPolicy passwords, Map<String, Budget> rateLimits,
            Transport transport) {
        this(playerBudgetPercent, serverBudgetPercent, maxTrackedPlayers, concurrentDownloads, rateLimitsEnabled,
                globalConcurrentDownloads, timing, limits, fileQueueCapacity, passwords, rateLimits, transport,
                RepeatText.DEFAULTS);
    }
    public SecurityOptions(int playerBudgetPercent, int serverBudgetPercent, int maxTrackedPlayers,
            int concurrentDownloads, boolean rateLimitsEnabled, int globalConcurrentDownloads, Timing timing,
            Limits limits, int fileQueueCapacity, PasswordPolicy passwords, Map<String, Budget> rateLimits) {
        this(playerBudgetPercent, serverBudgetPercent, maxTrackedPlayers, concurrentDownloads, rateLimitsEnabled,
                globalConcurrentDownloads, timing, limits, fileQueueCapacity, passwords, rateLimits, Transport.DEFAULTS);
    }

    public SecurityOptions(int playerPercent, int serverPercent, int tracked, int downloads) {
        this(playerPercent, serverPercent, tracked, downloads, true, 12,
                new Timing(600, 30, 5, 1), new Limits(2000, 64, 512, 1_048_576), 16,
                PasswordPolicy.DEFAULTS, defaultBudgets());
    }
    public static Map<String, Budget> defaultBudgets() {
        return Map.ofEntries(
                Map.entry("hello", new Budget(true, 2, .2, 512, 128)),
                Map.entry("chat", new Budget(true, 5, 2, 200, 200)),
                Map.entry("read", new Budget(true, 12, 6, 400, 400)),
                Map.entry("group_write", new Budget(true, 4, 1, 80, 40)),
                Map.entry("group_create", new Budget(true, 1, .2, 20, 4)),
                Map.entry("password_try", new Budget(true, 3, .2, 20, 4)),
                Map.entry("voice_upload", new Budget(true, 2, .2, 40, 20)),
                Map.entry("voice_download", new Budget(true, 6, 2, 200, 100)),
                Map.entry("upload_bytes", new Budget(true, 2097152, 262144, 16777216, 2097152)),
                Map.entry("download_bytes", new Budget(true, 2097152, 1048576, 16777216, 8388608)),
                Map.entry("packet", new Budget(true, 128, 64, 16_384, 8_192)),
                Map.entry("packet_bytes", new Budget(true, 2_097_152, 1_048_576, 67_108_864, 33_554_432)),
                Map.entry("malformed", new Budget(true, 8, 1, 512, 128)));
    }
    /** Missing fields retain defaults so existing configuration files can still be loaded. */
    public static SecurityOptions parse(Map<String, Object> raw) {
        SecurityOptions d = DEFAULTS;
        Map<String, Object> time = section(raw, "timing"), limits = section(raw, "limits"),
                queues = section(raw, "queues"), passwords = section(raw, "passwords"),
                rates = section(raw, "rate_limits"), transport = section(raw, "transport"),
                repeat = section(raw, "repeat_text"), nativeChat = section(raw, "native_chat");
        int maxRecentMessages = integer(repeat, "max_recent_messages", d.repeatText.maxRecentMessages, 1, 32);
        int nativeQueueCapacity = integer(nativeChat, "queue_capacity", d.nativeChat.queueCapacity, 16, 4096);
        Map<String, Budget> budgets = new LinkedHashMap<>();
        for (String key : rates.keySet()) if (!d.rateLimits.containsKey(key))
            throw new ConfigException("Unknown security.rate_limits action: " + key);
        d.rateLimits.forEach((key, b) -> {
            Map<String, Object> r = section(rates, key);
            budgets.put(key, new Budget(bool(r, "enabled", b.enabled),
                    number(r, "player_burst", b.playerBurst, 1, 1073741824),
                    number(r, "player_per_second", b.playerPerSecond, .001, 1073741824),
                    number(r, "server_burst", b.serverBurst, 1, 1073741824),
                    number(r, "server_per_second", b.serverPerSecond, .001, 1073741824)));
        });
        return new SecurityOptions(integer(raw, "player_budget_percent", d.playerBudgetPercent, 1, 10000),
                integer(raw, "server_budget_percent", d.serverBudgetPercent, 1, 10000),
                integer(raw, "max_tracked_players", d.maxTrackedPlayers, 1, 65536),
                integer(raw, "concurrent_downloads", d.concurrentDownloads, 1, 128),
                bool(raw, "rate_limits_enabled", true),
                integer(raw, "global_concurrent_downloads", 12, 1, 128),
                new Timing(integer(time, "state_ttl_seconds", 600, 30, 86400),
                        integer(time, "cleanup_interval_seconds", 30, 1, 3600),
                        integer(time, "warning_interval_seconds", 5, 1, 3600),
                        integer(time, "minimum_voice_cooldown_seconds", 1, 0, 120)),
                new Limits(integer(limits, "max_text_length", 2000, 1, 2000),
                        integer(limits, "max_search_length", 64, 1, 64),
                        integer(limits, "max_group_name_raw_length", 512, 1, 512),
                        integer(limits, "max_voice_bytes", 1048576, 1024, 1048576)),
                integer(queues, "file_queue_capacity", 16, 1, 256),
                new PasswordPolicy(integer(passwords, "iterations", 600000, 100000, 2000000),
                        integer(passwords, "queue_capacity", 8, 1, 128),
                        integer(passwords, "max_length", 128, 1, 128)), budgets,
                new Transport(integer(transport, "assembly_quota_bytes", d.transport.assemblyQuotaBytes,
                                1_049_600, 268_435_456),
                        integer(transport, "assembly_timeout_seconds", d.transport.assemblyTimeoutSeconds, 1, 120),
                        integer(transport, "malformed_penalty_seconds", d.transport.malformedPenaltySeconds, 0, 300)),
                new RepeatText(bool(repeat, "enabled", d.repeatText.enabled),
                        integer(repeat, "window_seconds", d.repeatText.windowSeconds, 1, 300),
                        integer(repeat, "max_identical_messages", d.repeatText.maxIdenticalMessages, 1, maxRecentMessages),
                        maxRecentMessages),
                new NativeChat(nativeQueueCapacity, integer(nativeChat, "per_player_pending",
                                d.nativeChat.perPlayerPending, 1, Math.min(128, nativeQueueCapacity)),
                        integer(nativeChat, "messages_per_tick", d.nativeChat.messagesPerTick, 1, 256)),
                AuthenticationOptions.parse(section(raw, "authentication")));
    }
    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> map, String key) {
        if (!map.containsKey(key)) return Map.of();
        if (!(map.get(key) instanceof Map<?, ?> nested)) throw new ConfigException("Expected mapping: security." + key);
        return (Map<String, Object>) nested;
    }
    private static boolean bool(Map<String, Object> map, String key, boolean fallback) {
        Object value = map.getOrDefault(key, fallback);
        if (!(value instanceof Boolean b)) throw new ConfigException("Expected boolean: security." + key);
        return b;
    }
    private static int integer(Map<String, Object> map, String key, int fallback, int min, int max) {
        double value = number(map, key, fallback, min, max);
        if (value != Math.rint(value)) throw new ConfigException("Expected integer: security." + key);
        return (int) value;
    }
    private static double number(Map<String, Object> map, String key, double fallback, double min, double max) {
        Object value = map.getOrDefault(key, fallback);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()) || n.doubleValue() < min || n.doubleValue() > max)
            throw new ConfigException("Invalid security setting: " + key + " (" + min + ".." + max + ")");
        return n.doubleValue();
    }
}
