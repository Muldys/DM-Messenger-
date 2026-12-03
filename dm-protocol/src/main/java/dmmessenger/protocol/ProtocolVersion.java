package dmmessenger.protocol;

import java.util.Optional;

public final class ProtocolVersion {
    public static final int CURRENT = 4;
    // V4 carries a capability mask but defines no feature flags.
    public static final int SUPPORTED_CAPABILITIES = 0;

    private ProtocolVersion() { }

    public static Optional<Messages.Welcome> negotiate(Messages.Hello hello) {
        if (hello.protocol() != CURRENT || hello.capabilities() < 0) {
            return Optional.empty();
        }
        return Optional.of(new Messages.Welcome(CURRENT, hello.capabilities() & SUPPORTED_CAPABILITIES));
    }
}
