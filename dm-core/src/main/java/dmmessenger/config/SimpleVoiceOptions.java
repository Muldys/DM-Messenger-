package dmmessenger.config;

import java.util.Objects;

/** Simple Voice Chat uses a separate UDP endpoint and the common live voice policy limits. */
public record SimpleVoiceOptions(boolean enabled, LiveVoiceOptions transport) {
    public static final int DEFAULT_PORT = 24455;

    public SimpleVoiceOptions {
        Objects.requireNonNull(transport, "transport");
        if (enabled != transport.enabled())
            throw new ConfigException("live-voice.yml: Simple Voice Chat enabled state must match its transport");
    }
}
