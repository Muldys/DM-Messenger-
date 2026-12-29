package dmmessenger.messenger;

/** Mode and user mute policy, separate from immediate server/focus/deafen restrictions. */
public final class MicrophoneTalkState {
    private final MicrophoneReleaseDelay mute = new MicrophoneReleaseDelay();
    private final MicrophoneReleaseDelay ptt = new MicrophoneReleaseDelay();
    private boolean toggleMode, muteRequested;

    public MicrophoneTalkState(boolean toggleMode, boolean muted, long now) {
        this.toggleMode = toggleMode; muteRequested = muted;
        mute.update(!muted, now);
    }
    public void setToggleMode(boolean toggleMode, long now) {
        if (this.toggleMode == toggleMode) return;
        this.toggleMode = toggleMode;
        ptt.reset();
        // A toggle-mode latch must not block the hold-to-talk key in the new mode.
        if (!toggleMode) { muteRequested = false; mute.update(true, now); }
    }
    public void toggleMuted(long now) {
        muteRequested = !muteRequested;
        mute.update(!muteRequested, now);
    }
    public boolean muted(long now) { return !mute.update(!muteRequested, now); }
    public boolean transmit(boolean keyHeld, boolean allowed, long now) {
        if (!allowed || muted(now)) { ptt.reset(); return false; }
        return toggleMode || ptt.update(keyHeld, now);
    }
    public void released(long now) { ptt.update(false, now); }
    public void resetPtt() { ptt.reset(); }
}
