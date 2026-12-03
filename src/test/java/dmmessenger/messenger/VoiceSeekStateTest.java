package dmmessenger.messenger;

import dmmessenger.client.audio.VoiceAudioEngine;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VoiceSeekStateTest {
    // Hold the engine monitor so these command-state tests never open an audio device.
    private static final byte[] AUDIO = VoiceMessageCodec.encode(new byte[3_200], 16_000);

    @Test
    void seekingBeforePlaybackStaysPausedAndPlayResumesFromThatPosition() {
        VoiceAudioEngine audio = VoiceAudioEngine.get();
        synchronized (audio) {
            try {
                audio.seek(101L, AUDIO, 0.4F);
                assertTrue(audio.isPaused(101L));
                assertEquals(0.4F, audio.progress(101L));
                audio.play(101L, AUDIO);
                assertFalse(audio.isPaused(101L));
                assertEquals(0.4F, audio.progress(101L));
            } finally {
                audio.stopPlayback();
            }
        }
    }

    @Test
    void seekingPreservesBothPlayingAndPausedModes() {
        VoiceAudioEngine audio = VoiceAudioEngine.get();
        synchronized (audio) {
            try {
                audio.play(102L, AUDIO);
                audio.seek(102L, AUDIO, 0.75F);
                assertFalse(audio.isPaused(102L));
                assertEquals(0.75F, audio.progress(102L));
                audio.play(102L, AUDIO);
                assertTrue(audio.isPaused(102L));
                audio.seek(102L, AUDIO, 1F);
                assertTrue(audio.isPaused(102L));
                assertEquals(1F, audio.progress(102L));
                audio.seek(102L, AUDIO, 0.2F);
                assertTrue(audio.isPaused(102L));
                assertEquals(0.2F, audio.progress(102L));
            } finally {
                audio.stopPlayback();
            }
        }
    }

    @Test
    void deferredSeekKeepsTheGestureModeWhenTheRecordingArrives() {
        VoiceAudioEngine audio = VoiceAudioEngine.get();
        synchronized (audio) {
            try {
                audio.markPendingSeek(103L, 0.6F, false);
                audio.receiveVoice(103L, AUDIO);
                assertTrue(audio.isPaused(103L));
                assertEquals(0.6F, audio.progress(103L));
                audio.stopPlayback();
                audio.markPendingSeek(104L, 0.8F, true);
                audio.receiveVoice(104L, AUDIO);
                assertFalse(audio.isPaused(104L));
                assertEquals(0.8F, audio.progress(104L));
            } finally {
                audio.stopPlayback();
            }
        }
    }
}
