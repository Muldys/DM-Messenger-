package dmmessenger.client.audio;

import dmmessenger.voice.plasmo.PlasmoVoiceClient.AudioFrame;
import org.junit.jupiter.api.Test;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CallAudioScopeTest {
    @Test void actualAudioIngressRejectsOldEpochProximityAndUnlistedSpeakersDuringPrivateCall() {
        UUID speaker = UUID.randomUUID(), outsider = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        try (var engine = new LiveVoiceAudioEngine(ignored -> { }, () -> { }, false)) {
            engine.setConversationScope(first, Set.of(speaker));
            assertFalse(engine.receive(frame(speaker, null)));
            assertFalse(engine.receive(frame(outsider, first)));
            assertTrue(engine.receive(frame(speaker, first)));
            engine.setConversationScope(second, Set.of(speaker));
            assertFalse(engine.receive(frame(speaker, first)));
            assertTrue(engine.receive(frame(speaker, second)));
            engine.setConversationScope(null, Set.of());
            assertFalse(engine.receive(frame(speaker, second)));
            assertTrue(engine.receive(frame(speaker, null)));
        }
    }
    @Test void authorizedCallAudioHasNoProximityAttenuationAndOrdinaryAudioStillDoes() {
        assertEquals(1, LiveVoiceAudioEngine.playbackGain(UUID.randomUUID(), null, (short) 32));
        assertEquals(1, LiveVoiceAudioEngine.playbackGain(UUID.randomUUID(), 10000F, (short) 32));
        assertEquals(0, LiveVoiceAudioEngine.playbackGain(null, null, (short) 32));
        assertEquals(0, LiveVoiceAudioEngine.playbackGain(null, 10000F, (short) 32));
        assertEquals(.5F, LiveVoiceAudioEngine.playbackGain(null, 16F, (short) 32));
    }
    @Test void normalAndOpenGroupsMayHearProximityWithoutAdmittingOtherPrivateScopes() {
        UUID member = UUID.randomUUID(), outsider = UUID.randomUUID(), group = UUID.randomUUID();
        try (var engine = new LiveVoiceAudioEngine(ignored -> { }, () -> { }, false)) {
            engine.setConversationScope(group, Set.of(member), true);
            assertTrue(engine.receive(frame(outsider, null)));
            assertTrue(engine.receive(frame(member, group)));
            assertFalse(engine.receive(frame(outsider, group)));
            assertFalse(engine.receive(frame(outsider, UUID.randomUUID())));
            engine.setConversationScope(group, Set.of(member), false);
            assertFalse(engine.receive(frame(outsider, null)));
        }
    }
    @Test void nativeGroupAudioHasNoDistanceAttenuationButCannotBypassPrivateCallScope() {
        assertEquals(1F, LiveVoiceAudioEngine.playbackGain(null, null, (short) 32, true));
        assertEquals(0F, LiveVoiceAudioEngine.playbackGain(null, null, (short) 32, false));
        var buffer = new LiveVoiceAudioEngine.FrameBuffer();
        assertTrue(buffer.offer(1, new byte[]{1}, 0, (short) 32, true));
        assertTrue(buffer.offer(2, new byte[]{2}, 0, (short) 32, false));
        assertTrue(buffer.poll(40_000_000L).groupAudio());
        assertFalse(buffer.poll(60_000_000L).groupAudio());
        try (var engine = new LiveVoiceAudioEngine(ignored -> { }, () -> { }, false)) {
            engine.setConversationScope(UUID.randomUUID(), Set.of());
            assertFalse(engine.receive(frame(UUID.randomUUID(), null), true));
        }
    }
    private static AudioFrame frame(UUID player, UUID scope) {
        return new AudioFrame(player, UUID.randomUUID(), 1, (short) 32, new byte[]{(byte) 0xf8, (byte) 0xff, (byte) 0xfe}, scope);
    }
}
