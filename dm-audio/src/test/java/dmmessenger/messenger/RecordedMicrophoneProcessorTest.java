package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class RecordedMicrophoneProcessorTest {
    @Test void disabledSuppressionPreservesQuietPcmWithoutTheLiveThresholdGate() {
        byte[] raw = pcm(44_100, 1, new Random(7));
        var processed = RecordedMicrophoneProcessor.process(raw, 44_100, false, () -> false);
        assertArrayEquals(raw, processed.pcm()); assertEquals(44_100, processed.sampleRate());
        assertEquals("", processed.error());
    }

    @Test void delayedNativeFrameIsFlushedAndPartialLastFrameIsPreservedExactly() {
        byte[] raw = pcm(1123, 1000, new Random(13));
        short[][] previous = {new short[480]};
        byte[] processed = RecordedMicrophoneProcessor.processFrames(raw, frame -> {
            short[] current = frame.clone();
            System.arraycopy(previous[0], 0, frame, 0, frame.length);
            previous[0] = current;
        }, () -> false);
        assertArrayEquals(raw, processed);
    }

    @Test void realNativeNoiseSuppressionIsAppliedToTheRecordingBeforeVoiceMessageEncoding() {
        byte[] raw = pcm(48_000 * 3, 1000, new Random(41));
        var processed = RecordedMicrophoneProcessor.process(raw, 48_000, true, () -> false);
        assertEquals("", processed.error(), "Native library and model must actually load");
        assertEquals(48_000, processed.sampleRate()); assertEquals(raw.length, processed.pcm().length);
        assertTrue(power(processed.pcm(), 48_000) < power(raw, 48_000) * .1);
        byte[] encoded = VoiceMessageCodec.encode(processed.pcm(), processed.sampleRate());
        assertEquals(3000, VoiceMessageCodec.durationMs(encoded));
        assertEquals(raw.length, VoiceMessageCodec.decode(encoded).pcm().length);
    }

    @Test void non48kRecordingIsResampledForTheNativeModelAndCancellationHasNoOutput() {
        byte[] raw = pcm(24_000, 400, new Random(4));
        var processed = RecordedMicrophoneProcessor.process(raw, 24_000, true, () -> false);
        assertEquals("", processed.error()); assertEquals(48_000, processed.sampleRate());
        assertEquals(raw.length * 2, processed.pcm().length);
        assertEquals(0, RecordedMicrophoneProcessor.process(raw, 24_000, true, () -> true).pcm().length);
    }
    private static byte[] pcm(int samples, int amplitude, Random random) {
        byte[] result = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            short sample = (short) (random.nextInt(amplitude * 2 + 1) - amplitude);
            result[i * 2] = (byte) sample; result[i * 2 + 1] = (byte) (sample >> 8);
        }
        return result;
    }
    private static double power(byte[] pcm, int skipSamples) {
        double result = 0;
        for (int i = skipSamples * 2; i < pcm.length; i += 2) {
            short value = (short) ((pcm[i] & 255) | pcm[i + 1] << 8);
            result += (double) value * value;
        }
        return result;
    }
}
