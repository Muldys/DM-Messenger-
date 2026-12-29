package dmmessenger.messenger;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Optional speech denoising of a completed recording. Never applies the live transmission gate. */
public final class RecordedMicrophoneProcessor {
    private static final int RATE = 48_000, FRAME = 480;
    public record Result(byte[] pcm, int sampleRate, String error) { }
    @FunctionalInterface interface FrameProcessor { void process(short[] pcm); }
    private RecordedMicrophoneProcessor() { }

    public static Result process(byte[] pcm, int sampleRate, boolean suppression, BooleanSupplier cancelled) {
        Objects.requireNonNull(pcm); Objects.requireNonNull(cancelled);
        if ((pcm.length & 1) != 0 || sampleRate < 8000 || sampleRate > 192000)
            throw new IllegalArgumentException("Expected mono PCM16 and a supported rate");
        if (cancelled.getAsBoolean()) return new Result(new byte[0], sampleRate, "");
        if (!suppression || pcm.length == 0) return new Result(pcm, sampleRate, "");
        byte[] source = sampleRate == RATE ? pcm : PcmResampler.resample(pcm, sampleRate, RATE, cancelled);
        if (cancelled.getAsBoolean()) return new Result(new byte[0], RATE, "");
        try (var denoiser = new RnNoiseSuppressor()) {
            return new Result(processFrames(source, denoiser::process, cancelled), RATE, "");
        } catch (Exception | LinkageError error) {
            // A missing native model must neither destroy the recording nor pretend to suppress it.
            return new Result(pcm, sampleRate, "RNNoise unavailable: " + error.getClass().getSimpleName());
        }
    }

    /** RNNoise has one 10 ms overlap frame: flush it and remove the initial delay, preserving every sample. */
    static byte[] processFrames(byte[] pcm, FrameProcessor processor, BooleanSupplier cancelled) {
        byte[] result = new byte[pcm.length];
        short[] frame = new short[FRAME];
        int samples = pcm.length / 2;
        for (int offset = 0; offset < samples + FRAME; offset += FRAME) {
            if (cancelled.getAsBoolean()) return new byte[0];
            Arrays.fill(frame, (short) 0);
            for (int i = 0; i < FRAME && offset + i < samples; i++)
                frame[i] = (short) ((pcm[(offset + i) * 2] & 255) | pcm[(offset + i) * 2 + 1] << 8);
            processor.process(frame);
            int destination = offset - FRAME;
            if (destination < 0) continue;
            for (int i = 0; i < FRAME && destination + i < samples; i++) {
                result[(destination + i) * 2] = (byte) frame[i];
                result[(destination + i) * 2 + 1] = (byte) (frame[i] >> 8);
            }
        }
        return result;
    }
}
