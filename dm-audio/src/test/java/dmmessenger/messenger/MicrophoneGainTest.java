package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class MicrophoneGainTest {
    @Test void quietSpeechGetsTheSelectedBoostWithoutNormalizingItsDynamics() {
        short[] pcm = {0, 100, -100, 1_000, -2_000, 4_000};

        new MicrophoneGain(48_000).apply(pcm, MicrophoneGain.DEFAULT_PERCENT);

        assertArrayEquals(new short[]{0, 200, -200, 2_000, -4_000, 8_000}, pcm);
    }

    @Test void silenceStaysSilentBeforeAndAfterALoudFrame() {
        var gain = new MicrophoneGain(48_000);
        short[] silence = new short[960];
        gain.apply(silence, 400);
        assertArrayEquals(new short[960], silence);
        gain.apply(new short[]{Short.MIN_VALUE, Short.MAX_VALUE}, 400);
        gain.apply(silence, 400);
        assertArrayEquals(new short[960], silence);
    }

    @Test void loudTransientsKeepTheirSignAndShapeWithoutClippingOrWrapping() {
        short[] pcm = {Short.MIN_VALUE, -16_384, 0, 16_384, Short.MAX_VALUE};

        new MicrophoneGain(48_000).apply(pcm, 400);

        assertArrayEquals(new short[]{-30_000, -15_000, 0, 15_000, 29_999}, pcm);
    }

    @Test void gainIsBoundedAndCanChangeDuringCapture() {
        var gain = new MicrophoneGain(48_000);
        short[] quiet = {1_000, -1_000};
        gain.apply(quiet, Integer.MAX_VALUE);
        assertArrayEquals(new short[]{4_000, -4_000}, quiet);
        quiet = new short[]{1_000, -1_000};
        gain.apply(quiet, Integer.MIN_VALUE);
        assertArrayEquals(new short[]{500, -500}, quiet);
        assertEquals(50, MicrophoneGain.clampPercent(0));
        assertEquals(400, MicrophoneGain.clampPercent(500));
    }

    @Test void limiterReleasesGraduallyInsteadOfPumpingBetweenFrames() {
        var gain = new MicrophoneGain(48_000);
        gain.apply(new short[]{30_000}, 200);
        short[] quiet = new short[960];
        Arrays.fill(quiet, (short) 1_000);

        gain.apply(quiet, 200);

        assertEquals(1_000, quiet[0]);
        assertTrue(quiet[959] > quiet[0]);
        assertTrue(quiet[959] < 1_200, "Gain should recover over time, not jump on the next frame");
        gain.apply(new short[48_000], 200);
        short[] recovered = {1_000};
        gain.apply(recovered, 200);
        assertEquals(2_000, recovered[0]);
    }

    @Test void releaseDependsOnElapsedAudioTimeRatherThanRateOrFrameBoundaries() {
        assertEquals(recoveredSample(16_000, 1), recoveredSample(48_000, 1), 1);
        assertEquals(recoveredSample(48_000, 1), recoveredSample(48_000, 10));
        assertThrows(IllegalArgumentException.class, () -> new MicrophoneGain(0));
    }

    private static short recoveredSample(int rate, int frames) {
        var gain = new MicrophoneGain(rate);
        gain.apply(new short[]{30_000}, 200);
        for (int i = 0; i < frames; i++) gain.apply(new short[rate / 10 / frames], 200);
        short[] quiet = {1_000};
        gain.apply(quiet, 200);
        return quiet[0];
    }
}
