package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class VoiceMessageCodecTest {
    @Test
    void roundTripsFrameBoundariesAndTrimsEncoderDelay() {
        for (int rate : new int[]{16_000, 24_000, 48_000}) {
            for (int samples : new int[]{1, rate / 50 - 1, rate / 50, rate / 50 + 1, rate / 4 + 19}) {
                byte[] original = tone(rate, samples, 713);
                byte[] audio = VoiceMessageCodec.encode(original, rate);
                VoiceMessageCodec.Decoded decoded = VoiceMessageCodec.decode(audio);
                assertEquals(rate, decoded.sampleRate());
                assertEquals(original.length, decoded.pcm().length);
                int milliseconds = (samples * 1000 + rate - 1) / rate;
                assertEquals(milliseconds, VoiceMessageCodec.durationMs(audio));
                assertTrue(VoiceMessageCodec.isValid(audio, milliseconds));
                assertFalse(VoiceMessageCodec.isValid(audio, milliseconds - 1));

                if (samples > rate / 5) {
                    double body = correlation(original, decoded.pcm(), rate / 25, samples);
                    double tail = correlation(original, decoded.pcm(), samples - rate / 100, samples);
                    assertTrue(body > 0.9, "rate=" + rate + " body correlation=" + body);
                    assertTrue(tail > 0.85, "rate=" + rate + " tail correlation=" + tail);
                }
            }
        }
    }

    @Test
    void maximumDurationFitsTheTransportBudget() {
        int rate = VoiceMessageCodec.DEFAULT_SAMPLE_RATE;
        int seconds = VoiceMessageCodec.MAX_DURATION_MS / 1000;
        byte[] audio = VoiceMessageCodec.encode(new byte[rate * seconds * 2], rate);
        assertTrue(audio.length <= 1_048_576);
        assertEquals(VoiceMessageCodec.MAX_DURATION_MS, VoiceMessageCodec.durationMs(audio));
    }

    @Test
    void readsLegacyAndRejectsLegacySizeMismatchBeforeDecoding() {
        byte[] legacy = AdpcmCodec.encode(tone(16_000, 1601, 551));
        VoiceMessageCodec.Decoded decoded = VoiceMessageCodec.decode(legacy);
        assertEquals(16_000, decoded.sampleRate());
        assertArrayEquals(AdpcmCodec.decode(legacy), decoded.pcm());
        assertEquals(101, VoiceMessageCodec.durationMs(legacy));
        assertInvalid(Arrays.copyOf(legacy, legacy.length - 1));
        assertInvalid(Arrays.copyOf(legacy, legacy.length + 1));
        assertInvalid(ByteBuffer.allocate(4).putInt(Integer.MAX_VALUE).array());
    }

    @Test
    void rejectsMalformedOpusHeadersAndPackets() {
        byte[] audio = VoiceMessageCodec.encode(tone(48_000, 2000, 900), 48_000);
        assertTrue(VoiceMessageCodec.isValid(audio, 1000));
        assertInvalid(Arrays.copyOf(audio, audio.length - 1));
        assertInvalid(Arrays.copyOf(audio, audio.length + 1));
        byte[] invalid = audio.clone();
        invalid[4] = 2;
        assertInvalid(invalid);
        invalid = audio.clone();
        ByteBuffer.wrap(invalid).putInt(8, Integer.MAX_VALUE);
        assertInvalid(invalid);
        invalid = audio.clone();
        ByteBuffer.wrap(invalid).putShort(12, (short) 65535);
        assertInvalid(invalid);
        invalid = audio.clone();
        invalid[14] = (byte) 0x80; // advertises a 2.5 ms Opus frame
        assertInvalid(invalid);
        invalid = audio.clone();
        invalid[14] |= 3;
        invalid[15] = 0x41; // single frame with padding
        invalid[16] = (byte) 255;
        assertInvalid(invalid);
    }

    @Test
    void resamplingPreservesDurationAndAttenuatesFrequenciesAboveTargetNyquist() {
        byte[] pass = PcmResampler.resample(tone(44_100, 4410, 1400), 44_100, 48_000);
        assertEquals(4800 * 2, pass.length);
        assertTrue(correlation(tone(48_000, 4800, 1400), pass, 100, 4700) > 0.999);

        byte[] stop = PcmResampler.resample(tone(48_000, 4800, 12_000), 48_000, 16_000);
        assertEquals(1600 * 2, stop.length);
        ByteBuffer samples = ByteBuffer.wrap(stop).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 100; i < 1500; i++) assertTrue(Math.abs(samples.getShort(i * 2)) < 100);
    }

    private static void assertInvalid(byte[] audio) {
        assertFalse(VoiceMessageCodec.isValid(audio, VoiceMessageCodec.MAX_DURATION_MS));
        assertEquals(0, VoiceMessageCodec.durationMs(audio));
        assertEquals(0, VoiceMessageCodec.decode(audio).pcm().length);
    }

    private static byte[] tone(int rate, int samples, int frequency) {
        ByteBuffer pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < samples; i++) {
            pcm.putShort((short) (12_000 * Math.sin(2 * Math.PI * frequency * i / rate)));
        }
        return pcm.array();
    }

    private static double correlation(byte[] original, byte[] result, int start, int end) {
        ByteBuffer a = ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer b = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN);
        double dot = 0;
        double powerA = 0;
        double powerB = 0;
        for (int i = start; i < end; i++) {
            int x = a.getShort(i * 2);
            int y = b.getShort(i * 2);
            dot += x * y;
            powerA += x * x;
            powerB += y * y;
        }
        return dot / Math.sqrt(powerA * powerB);
    }
}
