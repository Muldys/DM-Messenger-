package dmmessenger.client.audio;

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

import dmmessenger.client.audio.LiveVoiceAudioEngine.EncodedFrame;
import dmmessenger.client.audio.LiveVoiceAudioEngine.FrameBuffer;

class LiveVoiceAudioEngineTest {
    @Test void remoteSpeechIndicatorIgnoresSilenceAndNoiseWithoutModifyingPcm() {
        short[] silence = new short[960];
        assertFalse(LiveVoiceAudioEngine.audibleSpeech(silence, 1F));
        short[] noise = new short[960];
        for (int i = 0; i < noise.length; i++) noise[i] = (short) (i % 2 == 0 ? 16 : -16);
        assertFalse(LiveVoiceAudioEngine.audibleSpeech(noise, 1F));
        short[] dcOffset = new short[960];
        java.util.Arrays.fill(dcOffset, (short) 2_000);
        assertFalse(LiveVoiceAudioEngine.audibleSpeech(dcOffset, 1F), "DC offset is not speech");
        short[] speech = new short[960];
        for (int i = 0; i < speech.length; i++) {
            speech[i] = (short) Math.round(2_000 * Math.sin(2 * Math.PI * 440 * i / 48_000));
        }
        short[] original = speech.clone();
        assertTrue(LiveVoiceAudioEngine.audibleSpeech(speech, .5F));
        assertFalse(LiveVoiceAudioEngine.audibleSpeech(speech, .01F));
        assertFalse(LiveVoiceAudioEngine.audibleSpeech(speech, 0F));
        assertArrayEquals(original, speech, "HUD detection must not gate or modify playback PCM");
    }

    @Test void playbackClockDoesNotAccumulateThreadWakeupDelay() {
        long deadline = 0;
        for (int tick = 0; tick < 100; tick++) {
            // Windows can wake a worker late; that delay must not stretch every audio frame.
            deadline = LiveVoiceAudioEngine.nextPlaybackTick(deadline, deadline + TimeUnit.MILLISECONDS.toNanos(2));
        }
        assertEquals(TimeUnit.SECONDS.toNanos(2), deadline);
    }

    @Test void playbackClockDoesNotBurstOldFramesAfterALongStall() {
        assertEquals(TimeUnit.MILLISECONDS.toNanos(220),
                LiveVoiceAudioEngine.nextPlaybackTick(0, TimeUnit.MILLISECONDS.toNanos(200)));
    }

    @Test void jitterBufferWaitsForAShortLeadThenAbsorbsUnevenPacketDelivery() {
        var buffer = new LiveVoiceAudioEngine.FrameBuffer();
        assertTrue(buffer.offer(1, new byte[]{1}, 0));
        assertNull(buffer.poll(0), "Do not start a speaker with an empty jitter reserve");
        assertTrue(buffer.offer(2, new byte[]{2}, TimeUnit.MILLISECONDS.toNanos(27)));
        assertEquals(1, buffer.poll(TimeUnit.MILLISECONDS.toNanos(40)).sequence());
        assertTrue(buffer.offer(3, new byte[]{3}, TimeUnit.MILLISECONDS.toNanos(42)));
        assertEquals(2, buffer.poll(TimeUnit.MILLISECONDS.toNanos(60)).sequence());
        assertTrue(buffer.offer(4, new byte[]{4}, TimeUnit.MILLISECONDS.toNanos(77)));
        assertTrue(buffer.offer(5, new byte[]{5}, TimeUnit.MILLISECONDS.toNanos(78)));
        assertEquals(3, buffer.poll(TimeUnit.MILLISECONDS.toNanos(80)).sequence());
        assertEquals(4, buffer.poll(TimeUnit.MILLISECONDS.toNanos(100)).sequence());
        assertEquals(5, buffer.poll(TimeUnit.MILLISECONDS.toNanos(120)).sequence());
    }

    @Test void jitterBufferKeepsOnlySixLatestFramesAndCopiesThePacket() {
        var buffer = new LiveVoiceAudioEngine.FrameBuffer();
        byte[] encoded = {42};
        for (int i = 0; i < 10; i++) assertTrue(buffer.offer(i, encoded, 0));
        encoded[0] = 0;
        assertEquals(6, buffer.size());
        var frame = buffer.poll(TimeUnit.MILLISECONDS.toNanos(40));
        assertEquals(4, frame.sequence());
        assertEquals(42, frame.opus()[0]);
        assertFalse(buffer.offer(4, new byte[]{1}, 0));
        assertFalse(buffer.offer(8, new byte[]{1}, 0));
        assertFalse(buffer.offer(-1, new byte[]{1}, 0));
    }

    @Test void delayedFramesExpireAndEndOfTalkDoesNotResetSequence() {
        var buffer = new LiveVoiceAudioEngine.FrameBuffer();
        assertTrue(buffer.offer(1, new byte[]{1}, 0));
        assertNull(buffer.poll(TimeUnit.MILLISECONDS.toNanos(161)));
        buffer.end(10);
        assertFalse(buffer.offer(9, new byte[]{1}, 0));
        assertFalse(buffer.offer(10, new byte[]{1}, 0));
        assertTrue(buffer.offer(11, new byte[]{1}, 0));
        buffer.end(5);
        assertFalse(buffer.offer(10, new byte[]{1}, 0));
        assertEquals(11, buffer.poll(TimeUnit.MILLISECONDS.toNanos(40)).sequence());
    }

    @Test void mixingSaturatesInsteadOfWrappingAndUsesSharedVolumeRange() {
        byte[] pcm = LiveVoiceAudioEngine.mixPcm(new float[]{90_000, -90_000, 20_000, -20_000}, 50);
        assertEquals(Short.MAX_VALUE, sample(pcm, 0));
        assertEquals(Short.MIN_VALUE, sample(pcm, 1));
        assertEquals(10_000, sample(pcm, 2));
        assertEquals(-10_000, sample(pcm, 3));
        assertArrayEquals(new byte[4], LiveVoiceAudioEngine.mixPcm(new float[]{123, -123}, -1));
    }

    @Test void attenuationUsesEachFramesRadiusAndUnknownWorldEntitiesAreSilent() {
        assertEquals(.5F, LiveVoiceAudioEngine.spatialGain(16F, (short) 32));
        assertEquals(0F, LiveVoiceAudioEngine.spatialGain(16F, (short) 8));
        assertEquals(1F, LiveVoiceAudioEngine.spatialGain(0F, (short) 32));
        assertEquals(0F, LiveVoiceAudioEngine.spatialGain(null, (short) 32));
        assertEquals(0F, LiveVoiceAudioEngine.spatialGain(Float.NaN, (short) 32));
        assertEquals(0F, LiveVoiceAudioEngine.spatialGain(1F, (short) 0));
    }

    private static short sample(byte[] pcm, int index) {
        return (short) ((pcm[index * 2] & 255) | pcm[index * 2 + 1] << 8);
    }
}
