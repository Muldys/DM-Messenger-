package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class PcmResamplerTest {
    @Test
    void preservesBufferWhenRateDoesNotChange() {
        byte[] pcm = {1, 0, -1, -1};
        assertSame(pcm, PcmResampler.resample(pcm, 48_000, 48_000));
    }

    @Test
    void rejectsMalformedInputAndUnsupportedRates() {
        assertEquals(0, PcmResampler.resample(null, 48_000, 16_000).length);
        assertEquals(0, PcmResampler.resample(new byte[0], 48_000, 16_000).length);
        assertEquals(0, PcmResampler.resample(new byte[3], 48_000, 16_000).length);
        for (int rate : new int[]{7_999, 192_001}) {
            assertEquals(0, PcmResampler.resample(new byte[4], rate, 48_000).length);
            assertEquals(0, PcmResampler.resample(new byte[4], 48_000, rate).length);
        }
    }

    @Test
    void cancellationDiscardsPartialOutput() {
        assertEquals(0, PcmResampler.resample(new byte[4], 48_000, 48_000, () -> true).length);

        AtomicInteger checks = new AtomicInteger();
        byte[] result = PcmResampler.resample(new byte[4_800], 48_000, 16_000,
                () -> checks.incrementAndGet() >= 4);
        assertEquals(0, result.length);
    }
}
