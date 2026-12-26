package dmmessenger.messenger;

/** Fixed microphone gain with a peak limiter; one instance belongs to one capture session. */
public final class MicrophoneGain {
    public static final int DEFAULT_PERCENT = 200;
    public static final int MIN_PERCENT = 50;
    public static final int MAX_PERCENT = 400;
    private static final double PEAK_LIMIT = 30_000;
    private static final double RELEASE_SECONDS = 0.1;

    private final double release;
    private double attenuation = 1;

    public MicrophoneGain(int sampleRate) {
        if (sampleRate <= 0) throw new IllegalArgumentException("Sample rate must be positive");
        release = Math.exp(-1.0 / (sampleRate * RELEASE_SECONDS));
    }

    public static int clampPercent(int percent) {
        return Math.max(MIN_PERCENT, Math.min(MAX_PERCENT, percent));
    }

    /** Applies gain to signed mono PCM in place without adding capture latency. */
    public void apply(short[] pcm, int percent) {
        double gain = clampPercent(percent) / 100.0;
        int peak = 0;
        for (short sample : pcm) peak = Math.max(peak, Math.abs((int) sample));
        // Inspect the already captured frame so even its first transient stays below full scale.
        // Quiet frames retain the selected gain, rather than being normalized to a fixed level.
        double ceiling = peak == 0 ? 1 : Math.min(1, PEAK_LIMIT / (peak * gain));
        attenuation = Math.min(attenuation, ceiling);
        for (int i = 0; i < pcm.length; i++) {
            attenuation = Math.min(ceiling, 1 - (1 - attenuation) * release);
            pcm[i] = (short) Math.round(pcm[i] * gain * attenuation);
        }
    }
}
