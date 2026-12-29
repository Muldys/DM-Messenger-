package dmmessenger.client.audio;

import dmmessenger.messenger.MicrophoneReleaseDelay;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** A bounded recording tap on the live microphone's raw mono PCM. Never opens an audio device. */
public final class WarmMicrophoneCapture {
    private static final AtomicReference<Source> CURRENT = new AtomicReference<>();
    private WarmMicrophoneCapture() { }

    @FunctionalInterface interface StopScheduler {
        /** Returns a non-blocking cancellation action. */
        Runnable schedule(Runnable action, long delayNanos);
    }

    /** One release deadline per recording; repeated releases cannot extend the tail. */
    static final class ReleaseTail implements AutoCloseable {
        private final Runnable stop;
        private final StopScheduler scheduler;
        private Runnable cancel;
        private boolean requested, closed;
        ReleaseTail(Runnable stop, StopScheduler scheduler) {
            this.stop = Objects.requireNonNull(stop); this.scheduler = Objects.requireNonNull(scheduler);
        }
        synchronized boolean request() {
            if (requested || closed) return false;
            requested = true;
            cancel = scheduler.schedule(this::finish, MicrophoneReleaseDelay.DELAY_NS);
            return true;
        }
        private void finish() {
            synchronized (this) {
                if (closed) return;
                closed = true; cancel = null;
            }
            stop.run();
        }
        @Override public synchronized void close() {
            closed = true;
            if (cancel != null) { cancel.run(); cancel = null; }
        }
    }

    public static Source openSource(String device, int preferredRate, int hardwareRate) {
        if (hardwareRate < 8_000 || hardwareRate > 192_000) throw new IllegalArgumentException("hardware rate");
        var source = new Source(Objects.requireNonNull(device), preferredRate, hardwareRate);
        var old = CURRENT.getAndSet(source);
        if (old != null) old.close();
        return source;
    }

    public static Tap tryRecord(String device, int preferredRate, int seconds) {
        var source = CURRENT.get();
        return source == null ? null : source.record(device, preferredRate, seconds);
    }

    public static final class Source implements AutoCloseable {
        private final String device;
        private final int preferredRate, rate;
        private boolean closed;
        private Tap tap;
        private Source(String device, int preferredRate, int rate) {
            this.device = device; this.preferredRate = preferredRate; this.rate = rate;
        }
        private synchronized Tap record(String device, int preferredRate, int seconds) {
            if (closed || CURRENT.get() != this || !this.device.equals(device) || this.preferredRate != preferredRate
                    || tap != null && !tap.finished()) return null;
            tap = new Tap(rate, Math.max(1, Math.min(300, seconds)) * rate * 2);
            return tap;
        }
        /** Called only with fresh raw PCM, before live gain, suppression and gate processing. */
        public void offer(byte[] pcm) {
            Tap current;
            synchronized (this) { current = closed ? null : tap; }
            if (current != null) current.offer(pcm);
        }
        public synchronized boolean recording() { return !closed && tap != null && !tap.finished(); }
        @Override public void close() {
            Tap old;
            synchronized (this) { closed = true; old = tap; tap = null; }
            CURRENT.compareAndSet(this, null);
            if (old != null) old.cancel();
        }
    }

    public static final class Tap implements AutoCloseable {
        private static final int MAX_QUEUED_FRAMES = 32;
        private final int rate, limit;
        private final ArrayDeque<byte[]> frames = new ArrayDeque<>();
        private int offered, frameOffset;
        private boolean stopped, cancelled;
        private Tap(int rate, int limit) { this.rate = rate; this.limit = limit; }
        public int rate() { return rate; }
        private synchronized boolean finished() { return stopped || cancelled; }
        private synchronized void offer(byte[] pcm) {
            if (stopped || cancelled) return;
            if ((pcm.length & 1) != 0 || pcm.length > rate * 2 / 10 || frames.size() >= MAX_QUEUED_FRAMES) {
                cancel(); return;
            }
            int count = Math.min(pcm.length, limit - offered);
            if (count > 0) { frames.add(Arrays.copyOf(pcm, count)); offered += count; }
            if (offered >= limit) stopped = true;
            notifyAll();
        }
        /** Blocks only the voice-message recording worker, never the capture or render thread. */
        public synchronized int read(byte[] destination, int offset, int length) throws IOException, InterruptedException {
            Objects.checkFromIndexSize(offset, length, destination.length);
            if (length == 0) return 0;
            while (frames.isEmpty() && !stopped && !cancelled) wait();
            if (cancelled) throw new IOException("Shared microphone recording was interrupted");
            if (frames.isEmpty()) return -1;
            byte[] frame = frames.peek();
            int count = Math.min(length, frame.length - frameOffset);
            System.arraycopy(frame, frameOffset, destination, offset, count);
            frameOffset += count;
            if (frameOffset == frame.length) { frames.remove(); frameOffset = 0; }
            return count;
        }
        public synchronized void stop() { stopped = true; notifyAll(); }
        public synchronized void cancel() { cancelled = true; frames.clear(); frameOffset = 0; notifyAll(); }
        @Override public void close() { cancel(); }
    }
}
