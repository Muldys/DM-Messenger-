package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class VoicePlaybackPcmTest {
    @Test
    void gainAppliesToRequestedFramesAndPreservesSource() {
        byte[] input = pcm((short) 5, Short.MIN_VALUE, Short.MAX_VALUE, (short) 10_000);
        byte[] before = input.clone();
        byte[] output = pcm((short) 9, (short) 9, (short) 9, (short) 9);

        VoicePlaybackPcm.copyAtVolume(input, 2, output, 6, 50);

        assertArrayEquals(pcm((short) -16_384, (short) 16_384, (short) 5_000, (short) 9), output);
        assertArrayEquals(before, input);
    }

    @Test
    void gainClampsMuteAndFullScaleWithoutOverflow() {
        byte[] input = pcm(Short.MIN_VALUE, Short.MAX_VALUE);
        byte[] output = new byte[input.length];

        VoicePlaybackPcm.copyAtVolume(input, 0, output, output.length, Integer.MAX_VALUE);
        assertArrayEquals(input, output);

        VoicePlaybackPcm.copyAtVolume(input, 0, output, output.length, -1);
        assertArrayEquals(new byte[output.length], output);
    }

    @Test
    void waveformUsesFixedFullScaleAndIncludesEveryFrame() {
        byte[] differentLevels = pcm((short) 0, (short) 0, (short) 64, (short) -512,
                (short) 4_096, (short) 20_000, Short.MIN_VALUE);

        assertArrayEquals(new float[]{0F, 512 / 32_768F, 1F}, VoicePlaybackPcm.waveform(differentLevels, 3));
        assertArrayEquals(new float[]{0F, 0F}, VoicePlaybackPcm.waveform(new byte[4], 128));
        assertEquals(0, VoicePlaybackPcm.waveform(new byte[0], 128).length);
        assertEquals(128, VoicePlaybackPcm.waveform(new byte[100_000], 128).length);
    }

    @Test
    void seekingClampsToFrameBoundaries() {
        assertEquals(0, VoicePlaybackPcm.seekFrame(48_001, Float.NaN));
        assertEquals(0, VoicePlaybackPcm.seekFrame(48_001, -1F));
        assertEquals(24_001, VoicePlaybackPcm.seekFrame(48_001, 0.5F));
        assertEquals(48_001, VoicePlaybackPcm.seekFrame(48_001, 1F));
        assertEquals(48_001, VoicePlaybackPcm.seekFrame(48_001, Float.POSITIVE_INFINITY));
    }

    @Test
    void audibleCursorUsesSeekOffsetAndIgnoresQueuedAndDiscardedFrames() {
        int first = 36_000;
        int submitted = 41_000;
        long baseline = 200_000;
        assertEquals(first, VoicePlaybackPcm.audibleFrame(first, submitted, baseline, baseline - 1));
        assertEquals(first, VoicePlaybackPcm.audibleFrame(first, submitted, baseline, baseline));
        assertEquals(38_500, VoicePlaybackPcm.audibleFrame(first, submitted, baseline, baseline + 2_500));
        assertEquals(submitted, VoicePlaybackPcm.audibleFrame(first, submitted, baseline, baseline + 50_000));
    }

    private static byte[] pcm(short... samples) {
        ByteBuffer bytes = ByteBuffer.allocate(samples.length * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (short sample : samples) bytes.putShort(sample);
        return bytes.array();
    }
}
