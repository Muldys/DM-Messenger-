package dmmessenger.messenger;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BooleanSupplier;

/** Band-limited resampling for signed 16-bit little-endian mono PCM. */
public final class PcmResampler {
    private static final int PHASES = 256;
    private static final int RADIUS = 24;
    private static final byte[] EMPTY = new byte[0];

    private PcmResampler() {
    }

    public static byte[] resample(byte[] pcm, int from, int to) {
        return resample(pcm, from, to, () -> false);
    }

    public static byte[] resample(byte[] pcm, int from, int to, BooleanSupplier cancelled) {
        if (pcm == null || pcm.length == 0 || (pcm.length & 1) != 0
                || from < 8_000 || from > 192_000 || to < 8_000 || to > 192_000
                || cancelled.getAsBoolean()) return EMPTY;
        if (from == to) return pcm;

        int inputSamples = pcm.length / 2;
        long outputSamples = (inputSamples * (long) to + from / 2) / from;
        if (outputSamples == 0 || outputSamples > Integer.MAX_VALUE / 2) return EMPTY;

        double cutoff = 0.94 * Math.min(1.0, (double) to / from);
        int radius = (int) Math.ceil(RADIUS / cutoff);
        double[][] kernels = new double[PHASES + 1][2 * radius];
        for (int phase = 0; phase <= PHASES; phase++) {
            double[] kernel = kernels[phase];
            double sum = 0;
            for (int tap = 0; tap < kernel.length; tap++) {
                double offset = tap - radius + 1 - (double) phase / PHASES;
                double angle = Math.PI * offset / radius;
                double window = 0.42 + 0.5 * Math.cos(angle) + 0.08 * Math.cos(2 * angle);
                double sinc = offset == 0 ? cutoff : Math.sin(Math.PI * cutoff * offset) / (Math.PI * offset);
                kernel[tap] = sinc * window;
                sum += kernel[tap];
            }
            for (int tap = 0; tap < kernel.length; tap++) kernel[tap] /= sum;
        }

        if (cancelled.getAsBoolean()) return EMPTY;
        ByteBuffer input = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer output = ByteBuffer.allocate((int) outputSamples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (long position = 0; output.hasRemaining(); position += from) {
            if ((output.position() & 511) == 0 && cancelled.getAsBoolean()) return EMPTY;
            int center = (int) (position / to);
            int phase = (int) ((position % to * PHASES + to / 2) / to);
            double[] kernel = kernels[phase];
            double sample = 0;
            for (int tap = 0; tap < kernel.length; tap++) {
                int index = Math.max(0, Math.min(inputSamples - 1, center + tap - radius + 1));
                sample += input.getShort(index * 2) * kernel[tap];
            }
            output.putShort((short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample))));
        }
        return output.array();
    }
}
