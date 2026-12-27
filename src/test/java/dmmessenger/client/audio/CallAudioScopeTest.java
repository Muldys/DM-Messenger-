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
    private static AudioFrame frame(UUID player, UUID scope) {
        return new AudioFrame(player, UUID.randomUUID(), 1, (short) 32, new byte[]{(byte) 0xf8, (byte) 0xff, (byte) 0xfe}, scope);
    }
}
