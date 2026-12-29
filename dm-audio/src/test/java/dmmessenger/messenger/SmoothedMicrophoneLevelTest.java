package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SmoothedMicrophoneLevelTest {
    @Test void averagesPowerAndSettlesWithoutFollowingEveryTwentyMillisecondFluctuation() {
        var meter = new SmoothedMicrophoneLevel();
        var quiet = frame(100);
        var loud = frame(1000);
        meter.update(quiet, 48_000);
        double minimum = 0, maximum = -120;
        for (int i = 0; i < 200; i++) {
            double level = meter.update(i % 2 == 0 ? loud : quiet, 48_000);
            if (i > 100) { minimum = Math.min(minimum, level); maximum = Math.max(maximum, level); }
        }
        assertTrue(maximum - minimum < .6, "A 20 dB frame swing should produce a steady meter");
        double expected = 10 * Math.log10((100.0 * 100 + 1000.0 * 1000) / 2 / (32768.0 * 32768));
        assertEquals(expected, (minimum + maximum) / 2, .05);
    }

    @Test void silenceIsFiniteAndResetDoesNotKeepOldLevels() {
        var meter = new SmoothedMicrophoneLevel();
        assertEquals(-120, meter.update(new short[960], 48_000));
        meter.update(frame(2000), 48_000);
        meter.reset();
        assertEquals(LiveMicrophoneProcessor.levelDb(frame(100)), meter.update(frame(100), 48_000), 1e-9);
    }

    private static short[] frame(int amplitude) {
        short[] frame = new short[960];
        for (int i = 0; i < frame.length; i++) frame[i] = (short) (i % 2 == 0 ? amplitude : -amplitude);
        return frame;
    }
}
