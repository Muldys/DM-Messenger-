package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class StreamingPcmResamplerTest {
    private static final int[] DEVICE_RATES = {16_000, 24_000, 44_100, 48_000};

    @Test void deviceFramesConvertToAndFromExactlyTwentyMilliseconds() {
        for (int rate : DEVICE_RATES) {
            var capture = new StreamingPcmResampler(rate, 48_000);
            var playback = new StreamingPcmResampler(48_000, rate);
            for (int frame = 0; frame < 50; frame++) {
                assertEquals(1_920, capture.process(new byte[rate / 50 * 2]).length);
                assertEquals(rate / 50 * 2, playback.process(new byte[1_920]).length);
            }
        }
    }

    @Test void arbitraryChunkBoundariesPreserveTheExactContinuousSignalAndLength() {
        for (int rate : DEVICE_RATES) {
            assertChunkIndependent(rate, 48_000);
            assertChunkIndependent(48_000, rate);
        }
    }

    private static void assertChunkIndependent(int from, int to) {
        byte[] source = tone(from, 997, from / 3 + 17);
        byte[] whole = new StreamingPcmResampler(from, to).process(source);
        var converter = new StreamingPcmResampler(from, to);
        var chunks = new ByteArrayOutputStream();
        int position = 0;
        while (position < source.length) {
            int end = Math.min(source.length, position + (position % 578 + 1) * 2);
            chunks.writeBytes(converter.process(Arrays.copyOfRange(source, position, end)));
            position = end;
        }
        assertArrayEquals(whole, chunks.toByteArray(), from + " -> " + to);
        assertEquals(((source.length / 2L * to + from - 1) / from) * 2, whole.length);
    }

    @Test void silenceRemainsSilentAcrossEveryChunkBoundary() {
        for (int rate : DEVICE_RATES) {
            for (int[] pair : new int[][]{{rate, 48_000}, {48_000, rate}}) {
                var converter = new StreamingPcmResampler(pair[0], pair[1]);
                for (int i = 0; i < 10; i++) {
                    byte[] pcm = converter.process(new byte[742]);
                    assertArrayEquals(new byte[pcm.length], pcm);
                }
            }
        }
    }

    @Test void downsamplingRetainsSpeechBandAndRejectsAliasedHighFrequencies() {
        byte[] speechBand = new StreamingPcmResampler(48_000, 16_000).process(tone(48_000, 1_000, 4_800));
        byte[] aboveNyquist = new StreamingPcmResampler(48_000, 16_000).process(tone(48_000, 12_000, 4_800));
        assertTrue(rms(speechBand, 200) > 8_000);
        assertTrue(rms(aboveNyquist, 200) < 30);
    }

    @Test void sameRatePreservesSamplesAndMalformedPcmIsRejected() {
        byte[] pcm = tone(48_000, 1_000, 960);
        assertSame(pcm, new StreamingPcmResampler(48_000, 48_000).process(pcm));
        assertThrows(IllegalArgumentException.class, () -> new StreamingPcmResampler(7_999, 48_000));
        assertThrows(IllegalArgumentException.class, () -> new StreamingPcmResampler(48_000, 192_001));
        assertThrows(IllegalArgumentException.class, () -> new StreamingPcmResampler(48_000, 44_100).process(new byte[3]));
    }

    private static byte[] tone(int rate, int frequency, int samples) {
        byte[] pcm = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short value = (short) Math.round(12_000 * Math.sin(2 * Math.PI * frequency * i / rate));
            pcm[i * 2] = (byte) value;
            pcm[i * 2 + 1] = (byte) (value >> 8);
        }
        return pcm;
    }

    private static double rms(byte[] pcm, int skipSamples) {
        double sum = 0;
        for (int i = skipSamples; i < pcm.length / 2; i++) {
            short sample = (short) ((pcm[i * 2] & 255) | pcm[i * 2 + 1] << 8);
            sum += sample * (double) sample;
        }
        return Math.sqrt(sum / (pcm.length / 2 - skipSamples));
    }
}
