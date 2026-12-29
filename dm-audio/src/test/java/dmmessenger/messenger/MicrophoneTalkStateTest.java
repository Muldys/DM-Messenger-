package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MicrophoneTalkStateTest {
    private static final long MS = 1_000_000;
    @Test void switchingFromMutedToggleToPttClearsTheOldMuteLatch() {
        var state = new MicrophoneTalkState(true, false, 0);
        state.toggleMuted(0);
        assertTrue(state.muted(300 * MS));
        state.setToggleMode(false, 310 * MS);
        assertFalse(state.muted(310 * MS));
        assertFalse(state.transmit(false, true, 310 * MS));
        assertTrue(state.transmit(true, true, 311 * MS));
    }
    @Test void pttHasExactlyThreeHundredMillisecondsOfActualCaptureAfterRelease() {
        var state = new MicrophoneTalkState(false, false, 0);
        assertFalse(state.transmit(false, true, 0));
        assertTrue(state.transmit(true, true, MS));
        state.released(10 * MS);
        assertTrue(state.transmit(false, true, 309 * MS));
        assertFalse(state.transmit(false, true, 310 * MS));
        assertFalse(state.transmit(false, true, 600 * MS));
        assertTrue(state.transmit(true, true, 601 * MS));
    }
    @Test void repeatedMuteChecksDoNotExtendTheDeadlineAndUnmuteIsImmediate() {
        var state = new MicrophoneTalkState(true, false, 0);
        state.toggleMuted(MS);
        for (int i = 1; i < 301; i++) assertTrue(state.transmit(false, true, i * MS));
        assertFalse(state.transmit(false, true, 301 * MS));
        state.toggleMuted(302 * MS);
        assertTrue(state.transmit(false, true, 302 * MS));
    }
    @Test void unmuteDuringTheTailCancelsThePendingMute() {
        var state = new MicrophoneTalkState(true, false, 0);
        state.toggleMuted(0);
        state.toggleMuted(100 * MS);
        assertTrue(state.transmit(false, true, 400 * MS));
    }
    @Test void focusPermissionOrDeafenStopsImmediatelyAndDoesNotResumeAnOldTail() {
        var state = new MicrophoneTalkState(false, false, 0);
        assertTrue(state.transmit(true, true, 0));
        state.released(MS);
        assertFalse(state.transmit(false, false, 2 * MS));
        assertFalse(state.transmit(false, true, 3 * MS));
    }
}
