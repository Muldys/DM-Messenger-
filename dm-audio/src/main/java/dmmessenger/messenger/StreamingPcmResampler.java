package dmmessenger.messenger;

/**
 * Continuous band-limited conversion of signed 16-bit little-endian mono PCM.
 * Keeps a fixed filter delay and history across chunks; kernels are built once per stream.
 * Instances belong to one worker. There is no end padding, suitable for live audio.
 */
public final class StreamingPcmResampler {
    private static final int PHASES = 256;
    private static final int RADIUS = 24;
    private final int from;
    private final int to;
    private final int radius;
    private final double[][] kernels;
    private final short[] history;
    private long inputSamples;
    private long nextPosition;
    private short firstSample;

    public StreamingPcmResampler(int from, int to) {
        if (from < 8_000 || from > 192_000 || to < 8_000 || to > 192_000) {
            throw new IllegalArgumentException("Unsupported PCM sample rate");
        }
        this.from = from;
        this.to = to;
        double cutoff = .94 * Math.min(1.0, (double) to / from);
        radius = from == to ? 0 : (int) Math.ceil(RADIUS / cutoff);
        history = new short[2 * radius + 1];
        kernels = new double[from == to ? 0 : PHASES + 1][2 * radius];
        for (int phase = 0; phase < kernels.length; phase++) {
            double[] kernel = kernels[phase];
            double sum = 0;
            for (int tap = 0; tap < kernel.length; tap++) {
                double offset = tap - radius + 1 - (double) phase / PHASES;
                double angle = Math.PI * offset / radius;
                double window = .42 + .5 * Math.cos(angle) + .08 * Math.cos(2 * angle);
                double sinc = offset == 0 ? cutoff : Math.sin(Math.PI * cutoff * offset) / (Math.PI * offset);
                kernel[tap] = sinc * window;
                sum += kernel[tap];
            }
            for (int tap = 0; tap < kernel.length; tap++) kernel[tap] /= sum;
        }
    }

    /** Output count depends on total input, never on the chosen chunk boundaries. */
    public byte[] process(byte[] pcm) {
        if (pcm == null || (pcm.length & 1) != 0) throw new IllegalArgumentException("Expected whole PCM16 samples");
        if (from == to || pcm.length == 0) return pcm;
        long end = Math.multiplyExact(inputSamples + pcm.length / 2, (long) to);
        long count = Math.max(0, (end - nextPosition + from - 1) / from);
        if (count > Integer.MAX_VALUE / 2) throw new IllegalArgumentException("PCM chunk too large");
        byte[] output = new byte[(int) count * 2];
        int written = 0;
        for (int i = 0; i < pcm.length; i += 2) {
            short sample = (short) ((pcm[i] & 255) | pcm[i + 1] << 8);
            if (inputSamples == 0) firstSample = sample;
            history[(int) (inputSamples % history.length)] = sample;
            inputSamples++;
            while (nextPosition < inputSamples * to) {
                // Delay by radius input samples, so every tap is already captured.
                long center = nextPosition / to - radius;
                int phase = (int) ((nextPosition % to * PHASES + to / 2) / to);
                double[] kernel = kernels[phase];
                double value = 0;
                for (int tap = 0; tap < kernel.length; tap++) {
                    long index = center + tap - radius + 1;
                    value += (index < 0 ? firstSample : history[(int) (index % history.length)]) * kernel[tap];
                }
                int result = (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
                output[written++] = (byte) result;
                output[written++] = (byte) (result >> 8);
                nextPosition += from;
            }
        }
        return output;
    }
}
