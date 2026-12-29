package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

class LiveMicrophoneProcessorTest {
    private static short[] tone(int frame, double amplitude) {
        short[] pcm = new short[960];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) Math.round(amplitude
                * Math.sin(2 * Math.PI * 375 * (frame * pcm.length + i) / 48000));
        return pcm;
    }

    @Test void levelRejectsDcAndEmptyInputAndReportsDbfs() {
        assertEquals(-120, LiveMicrophoneProcessor.levelDb(new short[0]));
        short[] dc = new short[960]; Arrays.fill(dc, (short) 4000);
        assertEquals(-120, LiveMicrophoneProcessor.levelDb(dc));
        assertEquals(-33.32, LiveMicrophoneProcessor.levelDb(tone(0, 1000)), .05);
        assertEquals(-60, LiveMicrophoneProcessor.clampThreshold(-100));
        assertEquals(-15, LiveMicrophoneProcessor.clampThreshold(0));
    }

    @Test void thresholdClosesAudioImmediatelyAndChangesSensitivity() {
        try (var processor = new LiveMicrophoneProcessor(48000)) {
            short[] quiet = tone(0, 100);
            assertFalse(processor.processGate(quiet, -45));
            assertArrayEquals(new short[960], quiet);
            assertTrue(processor.processGate(tone(0, 100), -60));
        }
        try (var processor = new LiveMicrophoneProcessor(48000)) {
            assertFalse(processor.processGate(tone(0, 1000), -20));
        }
    }

    @Test void gateHoldsBetweenSyllablesThenClosesAndReopensWithoutStaleAudio() {
        try (var processor = new LiveMicrophoneProcessor(48000)) {
            assertTrue(processor.processGate(tone(0, 2000), -45));
            for (int i = 0; i < 10; i++) assertTrue(processor.processGate(new short[960], -45));
            assertFalse(processor.processGate(new short[960], -45));
            short[] quiet = null;
            for (int i = 0; i < 25; i++) { quiet = tone(i, 50); processor.processGate(quiet, -45); }
            assertArrayEquals(new short[960], quiet);
            assertTrue(processor.processGate(tone(0, 2000), -45));
        }
    }

    @Test void suppressionDisabledPreservesPcmExactly() {
        try (var processor = new LiveMicrophoneProcessor(48000)) {
            short[] pcm = tone(0, 30000), expected = pcm.clone();
            processor.suppressNoise(pcm, false);
            assertArrayEquals(expected, pcm);
            assertEquals("", processor.suppressionError());
        }
    }

    @Test void realNativeRnNoiseReducesStationaryNoiseWithoutUsingThresholdGate() {
        Random noise = new Random(41);
        double input = 0, output = 0;
        try (var processor = new LiveMicrophoneProcessor(48000)) {
            for (int frame = 0; frame < 150; frame++) {
                short[] pcm = new short[960];
                for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (noise.nextInt(2001) - 1000);
                if (frame >= 100) for (short sample : pcm) input += (double) sample * sample;
                processor.suppressNoise(pcm, true);
                assertEquals("", processor.suppressionError(), "Native library and model must actually load");
                if (frame >= 100) for (short sample : pcm) output += (double) sample * sample;
            }
        }
        assertTrue(output < input * .1, "RNNoise must attenuate this steady background by more than 10 dB");
    }

    @Test void twentyMillisecondFramesMatchTwoNativeTenMillisecondFrames() throws Exception {
        try (var whole = new RnNoiseSuppressor(); var halves = new RnNoiseSuppressor()) {
            for (int index = 0; index < 25; index++) {
                short[] pcm = tone(index, 10000), expected = pcm.clone();
                whole.process(pcm);
                short[] first = Arrays.copyOfRange(expected, 0, 480), second = Arrays.copyOfRange(expected, 480, 960);
                halves.process(first); halves.process(second);
                System.arraycopy(first, 0, expected, 0, 480); System.arraycopy(second, 0, expected, 480, 480);
                assertArrayEquals(expected, pcm);
            }
        }
    }

    @Test void disablingSuppressionClearsNativeHistoryAndClosingIsIdempotent() {
        var processor = new LiveMicrophoneProcessor(48000);
        processor.suppressNoise(tone(0, 20000), true);
        assertEquals("", processor.suppressionError());
        short[] bypass = tone(1, 20000), expected = bypass.clone();
        processor.suppressNoise(bypass, false);
        assertArrayEquals(expected, bypass);
        for (int i = 0; i < 10; i++) {
            short[] silence = new short[960];
            processor.suppressNoise(silence, true);
            assertArrayEquals(new short[960], silence);
        }
        processor.close(); processor.close();
        assertThrows(IllegalStateException.class, () -> processor.suppressNoise(new short[960], true));
    }

    @Test void filteringFailureIsVisibleAndBypassStillWorks() {
        try (var processor = new LiveMicrophoneProcessor(48000)) {
            processor.suppressNoise(new short[100], true);
            assertTrue(processor.suppressionError().contains("IllegalArgumentException"));
            short[] pcm = tone(0, 1000), expected = pcm.clone();
            processor.suppressNoise(pcm, true);
            assertArrayEquals(expected, pcm);
            processor.suppressNoise(pcm, false);
            assertEquals("", processor.suppressionError());
            processor.suppressNoise(new short[960], true);
            assertEquals("", processor.suppressionError());
        }
    }
}
