package dmmessenger.messenger;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** Process-local ownership shared by live capture and voice-message recording. */
public final class MicrophoneArbiter {
    public enum Owner { LIVE, RECORDING }

    private static final AtomicReference<Lease> CURRENT = new AtomicReference<>();

    private MicrophoneArbiter() { }

    public static Lease tryAcquire(Owner owner) {
        Lease lease = new Lease(Objects.requireNonNull(owner, "owner"));
        return CURRENT.compareAndSet(null, lease) ? lease : null;
    }

    public static Owner currentOwner() {
        Lease lease = CURRENT.get();
        return lease == null ? null : lease.owner;
    }

    public static final class Lease implements AutoCloseable {
        private final Owner owner;

        private Lease(Owner owner) { this.owner = owner; }
        public Owner owner() { return owner; }

        /** Repeated or stale close cannot release another capture session's ownership. */
        @Override public void close() { CURRENT.compareAndSet(this, null); }
    }
}
