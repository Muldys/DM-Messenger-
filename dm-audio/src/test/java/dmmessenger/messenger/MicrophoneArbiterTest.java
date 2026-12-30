package dmmessenger.messenger;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MicrophoneArbiterTest {
    @Test void liveAndRecordingAreExclusiveAndStaleReleaseCannotReleaseNewSession() {
        var old = MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.LIVE);
        assertNotNull(old);
        try {
            assertNull(MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.RECORDING));
            assertEquals(MicrophoneArbiter.Owner.LIVE, MicrophoneArbiter.currentOwner());
        } finally { old.close(); }
        try (var current = MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.RECORDING)) {
            assertNotNull(current);
            old.close();
            assertEquals(MicrophoneArbiter.Owner.RECORDING, MicrophoneArbiter.currentOwner());
            assertNull(MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.LIVE));
        }
        assertNull(MicrophoneArbiter.currentOwner());
    }

    @Test void concurrentCaptureRequestsGrantExactlyOneLease() throws Exception {
        int contenders = 8;
        var start = new CountDownLatch(1);
        var attempted = new CountDownLatch(contenders);
        var release = new CountDownLatch(1);
        var winners = new AtomicInteger();
        var workers = Executors.newFixedThreadPool(contenders);
        try {
            for (int i = 0; i < contenders; i++) workers.submit(() -> {
                try {
                    start.await();
                    try (var lease = MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.LIVE)) {
                        if (lease != null) winners.incrementAndGet();
                        attempted.countDown();
                        release.await();
                    }
                } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            });
            try {
                start.countDown();
                assertTrue(attempted.await(5, TimeUnit.SECONDS));
                assertEquals(1, winners.get());
            } finally { release.countDown(); }
        } finally {
            release.countDown();
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
        assertNull(MicrophoneArbiter.currentOwner());
    }
}
