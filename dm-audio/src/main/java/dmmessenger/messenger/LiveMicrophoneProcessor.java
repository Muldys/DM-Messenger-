package dmmessenger.messenger;

/** Live-only threshold gate and optional RNNoise speech denoising, owned by one capture worker. */
public final class LiveMicrophoneProcessor implements AutoCloseable {
    public static final int DEFAULT_THRESHOLD_DB = -45;
    public static final int MIN_THRESHOLD_DB = -60;
    public static final int MAX_THRESHOLD_DB = -15;
    private RnNoiseSuppressor suppressor;
    private final int holdSamples;
    private final double attack, release;
    private int hold;
    private double envelope;
    private boolean suppressionEnabled, closed;
    private String suppressionError = "";

    public LiveMicrophoneProcessor(int sampleRate) {
        if (sampleRate != 48_000) throw new IllegalArgumentException("Expected 48 kHz mono PCM");
        holdSamples = sampleRate / 5;
        attack = Math.exp(-1.0 / (sampleRate * .002));
        release = Math.exp(-1.0 / (sampleRate * .02));
    }

    public static int clampThreshold(int db) {
        return Math.max(MIN_THRESHOLD_DB, Math.min(MAX_THRESHOLD_DB, db));
    }

    /** AC RMS level in dBFS, independent of DC offset. */
    public static double levelDb(short[] pcm) {
        if (pcm.length == 0) return -120;
        double sum = 0, squares = 0;
        for (short sample : pcm) { sum += sample; squares += (double) sample * sample; }
        double mean = sum / pcm.length;
        double power = Math.max(0, squares / pcm.length - mean * mean);
        return power <= 0 ? -120 : Math.max(-120, 10 * Math.log10(power / (32768.0 * 32768.0)));
    }

    /** Convenience pipeline; the client calls suppressNoise before gain, then processGate. */
    public boolean process(short[] pcm, int thresholdDb, boolean noiseSuppression) {
        suppressNoise(pcm, noiseSuppression);
        return processGate(pcm, thresholdDb);
    }

    /** Native failure leaves the microphone usable and is exposed through suppressionError(). */
    public void suppressNoise(short[] pcm, boolean enabled) {
        requireOpen();
        if (enabled != suppressionEnabled) {
            closeSuppressor();
            suppressionError = "";
            suppressionEnabled = enabled;
        }
        if (!enabled || !suppressionError.isEmpty()) return;
        try {
            if (suppressor == null) suppressor = new RnNoiseSuppressor();
            suppressor.process(pcm);
        } catch (Exception | LinkageError error) {
            closeSuppressor();
            suppressionError = "RNNoise unavailable: " + error.getClass().getSimpleName()
                    + (error.getMessage() == null ? "" : " (" + error.getMessage() + ")");
        }
    }

    public String suppressionError() { return suppressionError; }

    /** Immediate gate activity; visual smoothing must never delay opening the gate. */
    public boolean processGate(short[] pcm, int thresholdDb) {
        requireOpen();
        boolean audible = levelDb(pcm) >= clampThreshold(thresholdDb);
        if (audible) hold = holdSamples;
        boolean active = audible || hold > 0;
        for (int i = 0; i < pcm.length; i++) {
            boolean open = audible || hold > 0;
            if (!audible && hold > 0) hold--;
            double target = open ? 1 : 0;
            envelope = target + (envelope - target) * (open ? attack : release);
            if (envelope < .0001) envelope = 0;
            pcm[i] = (short) Math.round(pcm[i] * envelope);
        }
        return active;
    }

    private void requireOpen() { if (closed) throw new IllegalStateException("Microphone processor is closed"); }
    private void closeSuppressor() {
        var previous = suppressor;
        suppressor = null;
        if (previous != null) {
            try { previous.close(); }
            catch (RuntimeException | LinkageError error) {
                suppressionError = "RNNoise cleanup unavailable: " + error.getClass().getSimpleName();
            }
        }
    }
    @Override public void close() {
        if (closed) return;
        closed = true;
        closeSuppressor();
    }
}
