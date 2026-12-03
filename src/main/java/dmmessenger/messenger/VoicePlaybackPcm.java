package dmmessenger.messenger;

import java.util.Arrays;

/** Playback operations for signed mono PCM16 in little-endian order. */
public final class VoicePlaybackPcm {
    private VoicePlaybackPcm() {
    }

    public static int clampVolume(int percent) {
        return Math.max(0, Math.min(100, percent));
    }

    public static void copyAtVolume(byte[] pcm, int offset, byte[] output, int length, int percent) {
        int volume = clampVolume(percent);
        if (volume == 100) {
            System.arraycopy(pcm, offset, output, 0, length);
            return;
        }
        if (volume == 0) {
            Arrays.fill(output, 0, length, (byte) 0);
            return;
        }
        float scale = volume / 100F;
        for (int i = 0; i < length; i += 2) {
            int sample = sampleAt(pcm, offset + i);
            int scaled = Math.round(sample * scale);
            output[i] = (byte) scaled;
            output[i + 1] = (byte) (scaled >> 8);
        }
    }

    public static float[] waveform(byte[] pcm, int maxBins) {
        int frames = pcm.length / 2;
        int bins = Math.max(0, Math.min(frames, maxBins));
        float[] peaks = new float[bins];
        int start = 0;
        for (int bin = 0; bin < bins; bin++) {
            int end = (int) ((bin + 1L) * frames / bins);
            int peak = 0;
            for (int frame = start; frame < end; frame++) {
                peak = Math.max(peak, Math.abs(sampleAt(pcm, frame * 2)));
            }
            peaks[bin] = peak / 32_768F;
            start = end;
        }
        return peaks;
    }

    private static short sampleAt(byte[] pcm, int offset) {
        return (short) ((pcm[offset] & 0xFF) | (pcm[offset + 1] << 8));
    }

    public static float seekFraction(float fraction) {
        return Float.isNaN(fraction) ? 0F : Math.max(0F, Math.min(1F, fraction));
    }

    public static int seekFrame(int totalFrames, float fraction) {
        return (int) Math.round(totalFrames * (double) seekFraction(fraction));
    }

    public static int audibleFrame(int startFrame, int submittedFrame, long lineStartFrame, long lineFrame) {
        long rendered = Math.max(0L, lineFrame - lineStartFrame);
        return startFrame + (int) Math.min(submittedFrame - startFrame, rendered);
    }
}
