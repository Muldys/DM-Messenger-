package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LiveMicrophoneProcessorTest {
    private static short[] tone(int frame, double amplitude, double noiseAmplitude) {
        short[] pcm = new short[960];
        for (int i = 0; i < pcm.length; i++) {
            int sample = frame * pcm.length + i;
            pcm[i] = (short) Math.round(amplitude * Math.sin(2 * Math.PI * 375 * sample / 48000)
                    + noiseAmplitude * Math.sin(2 * Math.PI * 1500 * sample / 48000));
        }
        return pcm;
    }

    @Test void levelRejectsDcAndEmptyInputAndReportsDbfs() {
        assertEquals(-120, LiveMicrophoneProcessor.levelDb(new short[0]));
        short[] dc = new short[960];
        java.util.Arrays.fill(dc, (short) 4000);
        assertEquals(-120, LiveMicrophoneProcessor.levelDb(dc));
        assertEquals(-33.32, LiveMicrophoneProcessor.levelDb(tone(0, 1000, 0)), .05);
        assertEquals(-60, LiveMicrophoneProcessor.clampThreshold(-100));
        assertEquals(-15, LiveMicrophoneProcessor.clampThreshold(0));
    }

    @Test void thresholdActuallyClosesAudioAndChangesSensitivity() {
        short[] quiet = tone(0, 100, 0);
        assertFalse(new LiveMicrophoneProcessor(48000).process(quiet, -45, false));
        assertArrayEquals(new short[960], quiet);
        assertTrue(new LiveMicrophoneProcessor(48000).process(tone(0, 100, 0), -60, false));
        assertFalse(new LiveMicrophoneProcessor(48000).process(tone(0, 1000, 0), -20, false));
    }

    @Test void gateHoldsBetweenSyllablesThenClosesAndReopensWithoutStaleAudio() {
        var processor = new LiveMicrophoneProcessor(48000);
        assertTrue(processor.process(tone(0, 2000, 0), -45, false));
        for (int i = 0; i < 10; i++) assertTrue(processor.process(new short[960], -45, false));
        assertFalse(processor.process(new short[960], -45, false));
        short[] quiet = tone(0, 50, 0);
        for (int i = 0; i < 25; i++) { quiet = tone(i, 50, 0); processor.process(quiet, -45, false); }
        assertArrayEquals(new short[960], quiet);
        assertTrue(processor.process(tone(0, 2000, 0), -45, false));
    }

    @Test void disabledSuppressionPreservesSteadySpeechSamples() {
        var processor = new LiveMicrophoneProcessor(48000);
        for (int i = 0; i < 5; i++) processor.process(tone(i, 4000, 0), -45, false);
        short[] pcm = tone(5, 4000, 0), expected = pcm.clone();
        processor.process(pcm, -45, false);
        assertArrayEquals(expected, pcm);
    }

    @Test void spectralSuppressionLearnsBackgroundAndReducesItDuringSpeech() {
        var processor = new LiveMicrophoneProcessor(48000);
        for (int i = 0; i < 50; i++) processor.process(tone(i, 0, 100), -45, true);
        short[] result = null;
        for (int i = 50; i < 70; i++) { result = tone(i, 3000, 100); processor.process(result, -45, true); }
        assertTrue(amplitude(result, 1500) < 50, "Steady background must be reduced while talking");
        assertTrue(amplitude(result, 375) > 2500, "Speech-band tone should retain most of its level");
    }

    @Test void spectralPathReconstructsSignalWithBoundedDelayAndToggleClearsHistory() {
        var processor = new LiveMicrophoneProcessor(48000);
        short[] result = null;
        for (int i = 0; i < 10; i++) { result = tone(i, 3000, 0); processor.process(result, -45, true); }
        assertEquals(3000, amplitude(result, 375), 3);
        result = tone(10, 3000, 0);
        short[] expected = result.clone();
        processor.process(result, -45, false);
        assertArrayEquals(expected, result);
        for (int i = 0; i < 30; i++) {
            result = new short[960];
            processor.process(result, -45, true);
        }
        assertArrayEquals(new short[960], result);
    }

    @Test void fullScaleInputRemainsBoundedOnBothPaths() {
        for (boolean suppression : new boolean[]{false, true}) {
            var processor = new LiveMicrophoneProcessor(48000);
            short[] pcm = null;
            for (int frame = 0; frame < 10; frame++) {
                pcm = tone(frame, 30000, 0);
                processor.process(pcm, -45, suppression);
            }
            assertEquals(30000, amplitude(pcm, 375), 5, "Loud input must not wrap or collapse");
        }
    }

    private static double amplitude(short[] pcm, double frequency) {
        double real = 0, imaginary = 0;
        for (int i = 0; i < pcm.length; i++) {
            double angle = 2 * Math.PI * frequency * i / 48000;
            real += pcm[i] * Math.cos(angle);
            imaginary += pcm[i] * Math.sin(angle);
        }
        return 2 * Math.hypot(real, imaginary) / pcm.length;
    }
}
