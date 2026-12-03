package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceMessageCancellationTest {
    @Test
    void cancelledDecodeReturnsNoPartialAudio() {
        byte[] audio = VoiceMessageCodec.encode(new byte[4_800], 24_000);
        assertTrue(VoiceMessageCodec.isValid(audio, 100));
        AtomicInteger checks = new AtomicInteger();

        VoiceMessageCodec.Decoded decoded = VoiceMessageCodec.decode(audio,
                () -> checks.incrementAndGet() >= 4);

        assertEquals(0, decoded.pcm().length);
        assertEquals(24_000, decoded.sampleRate());
    }

    @Test
    void cancellationBeforeInspectionReturnsDefaultRate() {
        VoiceMessageCodec.Decoded decoded = VoiceMessageCodec.decode(null, () -> true);
        assertEquals(0, decoded.pcm().length);
        assertEquals(VoiceMessageCodec.DEFAULT_SAMPLE_RATE, decoded.sampleRate());
    }
}
