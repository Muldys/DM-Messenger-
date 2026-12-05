package dmmessenger.protocol;

import java.util.Optional;

public final class ProtocolVersion {
    public static final int CURRENT = 4;
    public static final int CAP_VOICE_AVAILABILITY = 1;
    public static final int SUPPORTED_CAPABILITIES = CAP_VOICE_AVAILABILITY;

    private ProtocolVersion() { }

    public static Optional<Messages.Welcome> negotiate(Messages.Hello hello) {
        if (hello.protocol() != CURRENT || hello.capabilities() < 0) {
            return Optional.empty();
        }
        return Optional.of(new Messages.Welcome(CURRENT, hello.capabilities() & SUPPORTED_CAPABILITIES));
    }

    public static boolean accepts(Messages.Welcome welcome) {
        return welcome.protocol() == CURRENT && (welcome.capabilities() & ~SUPPORTED_CAPABILITIES) == 0;
    }
}
