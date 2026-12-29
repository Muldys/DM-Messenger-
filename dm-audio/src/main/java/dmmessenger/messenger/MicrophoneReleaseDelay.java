package dmmessenger.messenger;

/** Immediate opening and a fixed, non-extending 300 ms release. Caller supplies a monotonic clock. */
public final class MicrophoneReleaseDelay {
    public static final long DELAY_NS = 300_000_000L;
    private boolean open, releasing;
    private long releasedAt;

    public boolean update(boolean requested, long now) {
        if (requested) { open = true; releasing = false; }
        else if (open) {
            if (!releasing) { releasing = true; releasedAt = now; }
            if (now - releasedAt >= DELAY_NS) reset();
        }
        return open;
    }
    public void reset() { open = false; releasing = false; }
}
