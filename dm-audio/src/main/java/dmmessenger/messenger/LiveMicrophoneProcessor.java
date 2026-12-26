package dmmessenger.messenger;

/** Live-only noise gate and optional stationary-noise reduction, owned by one capture session. */
public final class LiveMicrophoneProcessor {
    public static final int DEFAULT_THRESHOLD_DB = -45;
    public static final int MIN_THRESHOLD_DB = -60;
    public static final int MAX_THRESHOLD_DB = -15;
    private final SpectralSuppressor suppressor = new SpectralSuppressor();
    private final int holdSamples;
    private final double attack, release;
    private int hold;
    private double envelope;
    private boolean suppressionEnabled;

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

    /** Returns gate activity for the HUD. Closed gate still emits silence to preserve packet timing. */
    public boolean process(short[] pcm, int thresholdDb, boolean noiseSuppression) {
        boolean audible = levelDb(pcm) >= clampThreshold(thresholdDb);
        if (audible) hold = holdSamples;
        boolean active = audible || hold > 0;
        if (noiseSuppression != suppressionEnabled) {
            suppressor.reset();
            suppressionEnabled = noiseSuppression;
        }
        if (noiseSuppression) suppressor.process(pcm, !active);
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

    /** 512-point STFT, 50% overlap, square-root Hann windows; ~11 ms processing delay. */
    private static final class SpectralSuppressor {
        private static final int SIZE = 512, HOP = SIZE / 2;
        private final double[] input = new double[SIZE], output = new double[SIZE * 2];
        private final double[] real = new double[SIZE], imaginary = new double[SIZE];
        private final double[] noise = new double[SIZE / 2 + 1], gains = new double[SIZE / 2 + 1];
        private final double[] window = new double[SIZE];
        private long position;
        private boolean learnedNoise;

        SpectralSuppressor() {
            for (int i = 0; i < SIZE; i++) window[i] = Math.sin(Math.PI * (i + .5) / SIZE);
            reset();
        }

        void reset() {
            java.util.Arrays.fill(input, 0);
            java.util.Arrays.fill(output, 0);
            java.util.Arrays.fill(noise, 0);
            java.util.Arrays.fill(gains, 1);
            position = 0;
            learnedNoise = false;
        }

        void process(short[] pcm, boolean quiet) {
            for (int i = 0; i < pcm.length; i++) {
                int slot = (int) (position % output.length);
                double sample = output[slot];
                output[slot] = 0;
                input[(int) (position % SIZE)] = pcm[i];
                pcm[i] = (short) Math.round(Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sample)));
                position++;
                if (position % HOP == 0) transform(quiet);
            }
        }

        private void transform(boolean quiet) {
            for (int i = 0; i < SIZE; i++) {
                real[i] = input[(int) ((position + i) % SIZE)] * window[i];
                imaginary[i] = 0;
            }
            fft(false);
            for (int bin = 0; bin <= SIZE / 2; bin++) {
                double power = real[bin] * real[bin] + imaginary[bin] * imaginary[bin];
                // Learn background during closed-gate periods, never learn speech as noise.
                if (quiet) noise[bin] = learnedNoise ? .9 * noise[bin] + .1 * power : power;
                double desired = Math.max(.12, Math.sqrt(Math.max(0, 1 - 1.5 * noise[bin] / Math.max(1, power))));
                gains[bin] = .65 * gains[bin] + .35 * desired;
                real[bin] *= gains[bin];
                imaginary[bin] *= gains[bin];
                if (bin > 0 && bin < SIZE / 2) {
                    real[SIZE - bin] *= gains[bin];
                    imaginary[SIZE - bin] *= gains[bin];
                }
            }
            if (quiet) learnedNoise = true;
            fft(true);
            for (int i = 0; i < SIZE; i++) output[(int) ((position + i) % output.length)] += real[i] * window[i];
        }

        private void fft(boolean inverse) {
            for (int i = 1, j = 0; i < SIZE; i++) {
                int bit = SIZE >> 1;
                for (; (j & bit) != 0; bit >>= 1) j ^= bit;
                j ^= bit;
                if (i < j) {
                    double swap = real[i]; real[i] = real[j]; real[j] = swap;
                    swap = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = swap;
                }
            }
            for (int length = 2; length <= SIZE; length <<= 1) {
                double angle = (inverse ? 2 : -2) * Math.PI / length;
                double stepReal = Math.cos(angle), stepImaginary = Math.sin(angle);
                for (int start = 0; start < SIZE; start += length) {
                    double wr = 1, wi = 0;
                    for (int j = 0; j < length / 2; j++) {
                        int even = start + j, odd = even + length / 2;
                        double tr = wr * real[odd] - wi * imaginary[odd];
                        double ti = wr * imaginary[odd] + wi * real[odd];
                        real[odd] = real[even] - tr; imaginary[odd] = imaginary[even] - ti;
                        real[even] += tr; imaginary[even] += ti;
                        double next = wr * stepReal - wi * stepImaginary;
                        wi = wr * stepImaginary + wi * stepReal; wr = next;
                    }
                }
            }
            if (inverse) for (int i = 0; i < SIZE; i++) { real[i] /= SIZE; imaginary[i] /= SIZE; }
        }
    }
}
