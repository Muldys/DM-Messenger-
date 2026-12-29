package dmmessenger.client.audio;

import org.junit.jupiter.api.Test;
import dmmessenger.messenger.MicrophoneReleaseDelay;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class WarmMicrophoneCaptureTest {
    private static final class ManualStopScheduler implements WarmMicrophoneCapture.StopScheduler {
        long now, deadline;
        int scheduled;
        boolean cancelled;
        Runnable task;
        @Override public Runnable schedule(Runnable action, long delayNanos) {
            task = action; deadline = now + delayNanos; scheduled++;
            return () -> cancelled = true;
        }
        void advance(long nanos) {
            now += nanos;
            if (!cancelled && task != null && now >= deadline) { var action = task; task = null; action.run(); }
        }
    }

    @Test void releaseTailCollectsRealAudioForExactly300msWithoutExtendingOnRepeatedRelease() throws Exception {
        assertEquals(300_000_000L, MicrophoneReleaseDelay.DELAY_NS);
        var clock = new ManualStopScheduler();
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 2);
             var tail = new WarmMicrophoneCapture.ReleaseTail(tap::stop, clock)) {
            assertTrue(tail.request());
            assertTrue(source.recording());
            clock.advance(100_000_000);
            source.offer(new byte[]{1, 2});
            assertFalse(tail.request());
            clock.advance(199_000_000);
            source.offer(new byte[]{3, 4});
            assertTrue(source.recording()); assertEquals(1, clock.scheduled);
            clock.advance(1_000_000);
            assertFalse(source.recording());
            source.offer(new byte[]{9, 9});
            byte[] data = new byte[2];
            assertEquals(2, tap.read(data, 0, 2)); assertArrayEquals(new byte[]{1, 2}, data);
            assertEquals(2, tap.read(data, 0, 2)); assertArrayEquals(new byte[]{3, 4}, data);
            assertEquals(-1, tap.read(data, 0, 2));
        }
    }

    @Test void cancellationImmediatelyDropsTailAndLateTimerCannotStopANewRecording() throws Exception {
        var clock = new ManualStopScheduler();
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 2)) {
            var tail = new WarmMicrophoneCapture.ReleaseTail(tap::stop, clock);
            assertTrue(tail.request());
            tap.cancel(); tail.close();
            assertTrue(clock.cancelled); assertFalse(source.recording());
            assertThrows(IOException.class, () -> tap.read(new byte[2], 0, 2));
            try (var next = WarmMicrophoneCapture.tryRecord("mic", 48_000, 1)) {
                clock.task.run(); // Simulate an already-dequeued stale scheduled task.
                assertTrue(source.recording());
                source.offer(new byte[]{5, 6});
                assertEquals(2, next.read(new byte[2], 0, 2));
            }
        }
    }

    @Test void durationCapCanFinishBeforeReleaseDeadlineAndDisposesItsTimer() throws Exception {
        var clock = new ManualStopScheduler();
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 1);
             var tail = new WarmMicrophoneCapture.ReleaseTail(tap::stop, clock)) {
            assertTrue(tail.request());
            byte[] data = new byte[1_920];
            for (int i = 0; i < 50; i++) { source.offer(data); assertEquals(1_920, tap.read(data, 0, data.length)); }
            assertFalse(source.recording()); assertEquals(-1, tap.read(data, 0, data.length));
            tail.close(); assertTrue(clock.cancelled);
            assertFalse(tail.request());
        }
    }

    @Test void recordingStartsWithFreshFramesAndCopiesMutableHardwareBuffer() throws Exception {
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000)) {
            source.offer(new byte[]{9, 9});
            try (var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 1)) {
                assertNotNull(tap); assertTrue(source.recording());
                byte[] frame = {1, 2, 3, 4}; source.offer(frame); frame[0] = 9;
                byte[] result = new byte[4];
                assertEquals(2, tap.read(result, 0, 2));
                assertEquals(2, tap.read(result, 2, 2));
                assertArrayEquals(new byte[]{1, 2, 3, 4}, result);
                tap.stop(); assertFalse(source.recording());
                assertEquals(-1, tap.read(result, 0, 4));
            }
        }
    }

    @Test void onlyOneMatchingDeviceRecordingCanUseTheCurrentSource() {
        try (var source = WarmMicrophoneCapture.openSource("mic", 44_100, 48_000)) {
            assertNull(WarmMicrophoneCapture.tryRecord("other", 44_100, 1));
            assertNull(WarmMicrophoneCapture.tryRecord("mic", 48_000, 1));
            try (var tap = WarmMicrophoneCapture.tryRecord("mic", 44_100, 1)) {
                assertNotNull(tap); assertEquals(48_000, tap.rate());
                assertNull(WarmMicrophoneCapture.tryRecord("mic", 44_100, 1));
                tap.cancel(); assertFalse(source.recording());
            }
            try (var next = WarmMicrophoneCapture.tryRecord("mic", 44_100, 1)) { assertNotNull(next); }
        }
    }

    @Test void sourceReplacementAbortsOldRecordingAndOldCloseCannotRemoveNewSource() throws Exception {
        var old = WarmMicrophoneCapture.openSource("old", 48_000, 48_000);
        try (var oldTap = WarmMicrophoneCapture.tryRecord("old", 48_000, 1);
             var current = WarmMicrophoneCapture.openSource("new", 48_000, 48_000)) {
            assertThrows(IOException.class, () -> oldTap.read(new byte[2], 0, 2));
            old.close();
            try (var currentTap = WarmMicrophoneCapture.tryRecord("new", 48_000, 1)) {
                assertNotNull(currentTap); assertTrue(current.recording());
            }
        } finally { old.close(); }
        assertNull(WarmMicrophoneCapture.tryRecord("new", 48_000, 1));
    }

    @Test void durationLimitEndsCaptureExactlyWithoutAcceptingLaterAudio() throws Exception {
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 0)) {
            byte[] frame = new byte[1_920], output = new byte[1_920];
            for (int i = 0; i < 50; i++) {
                source.offer(frame); assertEquals(1_920, tap.read(output, 0, output.length));
            }
            assertFalse(source.recording()); source.offer(frame);
            assertEquals(-1, tap.read(output, 0, output.length));
        }
    }

    @Test void slowReaderCancelsInsteadOfGrowingAnUnboundedAudioQueue() {
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 300)) {
            for (int i = 0; i < 33; i++) source.offer(new byte[1_920]);
            assertFalse(source.recording());
            assertThrows(IOException.class, () -> tap.read(new byte[2], 0, 2));
        }
    }

    @Test void stopAndCancelUnblockTheRecordingWorker() throws Exception {
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 1)) {
            var read = CompletableFuture.supplyAsync(() -> {
                try { return tap.read(new byte[2], 0, 2); }
                catch (Exception error) { throw new RuntimeException(error); }
            });
            tap.stop(); assertEquals(-1, read.get(1, TimeUnit.SECONDS));
        }
        try (var source = WarmMicrophoneCapture.openSource("mic", 48_000, 48_000);
             var tap = WarmMicrophoneCapture.tryRecord("mic", 48_000, 1)) {
            var read = CompletableFuture.supplyAsync(() -> assertThrows(IOException.class, () -> tap.read(new byte[2], 0, 2)));
            tap.cancel(); assertNotNull(read.get(1, TimeUnit.SECONDS));
        }
    }
}
