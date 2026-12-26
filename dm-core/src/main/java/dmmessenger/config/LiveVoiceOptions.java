package dmmessenger.config;

/** Live transport settings are applied when the voice component starts. */
public record LiveVoiceOptions(boolean enabled, String bindHost, int port, String publicHost,
        int publicPort, int maxDistance, int mtu, int maxPacketsPerSecond, int sessionTimeoutSeconds) {
    public static final LiveVoiceOptions DEFAULTS = new LiveVoiceOptions(false, "0.0.0.0", 24454,
            "", 0, 32, 1024, 100, 30);

    public LiveVoiceOptions {
        bindHost = host(bindHost, "bind_host", false);
        publicHost = host(publicHost, "public_host", true);
        range("port", port, 1, 65535);
        range("public_port", publicPort, 0, 65535);
        range("max_distance", maxDistance, 1, 128);
        range("mtu", mtu, 512, 1400);
        range("max_packets_per_second", maxPacketsPerSecond, 50, 250);
        range("session_timeout_seconds", sessionTimeoutSeconds, 10, 120);
    }

    /** A zero advertised port means the actual bound UDP port. */
    public int advertisedPort() { return publicPort == 0 ? port : publicPort; }

    private static String host(String value, String key, boolean allowEmpty) {
        if (value == null || (!allowEmpty && value.isBlank()) || value.length() > 253
                || !value.equals(value.trim()) || value.codePoints().anyMatch(Character::isWhitespace)
                || value.codePoints().anyMatch(Character::isISOControl))
            throw new ConfigException("live-voice.yml: " + key + " must be a host without whitespace or controls");
        return value;
    }

    private static void range(String key, int value, int minimum, int maximum) {
        if (value < minimum || value > maximum)
            throw new ConfigException("live-voice.yml: " + key + " must be " + minimum + ".." + maximum);
    }
}
