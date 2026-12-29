package dmmessenger.client.audio;

import org.junit.jupiter.api.Test;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.TargetDataLine;
import java.lang.reflect.Proxy;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

class WarmLiveCaptureTest {
    @Test void pttMonitorResetAndScopeChangesKeepOneDeviceOpenAndIdleAudioStaysLocal() throws Exception {
        var input = new FakeInput();
        var sent = new AtomicInteger();
        var ended = new AtomicInteger();
        var engine = new LiveVoiceAudioEngine(bytes -> sent.incrementAndGet(), ended::incrementAndGet, true, input);
        try {
            await(() -> input.opens.get() == 1);
            input.frame();
            await(() -> Double.isFinite(engine.inputLevelDb()));
            assertEquals(0, sent.get(), "A released PTT must still sample without encoding or transmitting");
            engine.setTransmitting(true);
            input.frame();
            await(() -> sent.get() == 1);
            engine.setTransmitting(false);
            await(() -> ended.get() == 1);
            int before = sent.get();
            engine.setCaptureMode(false, true);
            input.frame();
            await(input.frames::isEmpty);
            engine.setCaptureMode(false, false); // Same state as a minimized or unfocused window.
            engine.reset();
            engine.setConversationScope(java.util.UUID.randomUUID(), java.util.Set.of());
            input.frame();
            await(input.frames::isEmpty);
            assertEquals(before, sent.get());
            assertEquals(1, input.opens.get());
            assertEquals(1, input.encoderStarts.get(), "PTT and scope changes reuse the already initialized codec");
            assertEquals(0, input.closes.get(), "Only device changes and shutdown close the hardware line");
        } finally { engine.close(); }
        await(() -> input.closes.get() == 1);
    }

    @Test void eightyMillisecondHardwareBatchesKeepTheirNewestFrameInsteadOfBeingFlushedForever() throws Exception {
        var input = new FakeInput();
        var sent = new java.util.concurrent.LinkedBlockingQueue<byte[]>();
        var engine = new LiveVoiceAudioEngine(sent::offer, () -> { }, true, input);
        try {
            await(() -> input.opens.get() == 1);
            engine.setTransmitting(true);
            input.batch(4);
            assertNotNull(sent.poll(3, java.util.concurrent.TimeUnit.SECONDS), "One hardware batch must produce current audio immediately");
            assertEquals(0, input.flushes.get(), "Whole-batch flushing can starve Windows microphone capture");
            assertEquals(1, input.encoderStarts.get());
        } finally { engine.close(); }
        await(() -> input.closes.get() == 1);
    }

    @Test void recordingReusesWarmRawInputAndDoesNotBroadcastTheRecordedFrame() throws Exception {
        var input = new FakeInput();
        var sent = new AtomicInteger();
        var engine = new LiveVoiceAudioEngine(bytes -> sent.incrementAndGet(), () -> { }, true, input);
        try {
            await(() -> input.opens.get() == 1);
            input.frame();
            await(() -> Double.isFinite(engine.inputLevelDb()));
            try (var tap = WarmMicrophoneCapture.tryRecord("fake", 48_000, 1)) {
                assertNotNull(tap);
                engine.setTransmitting(true);
                input.frame();
                byte[] recorded = new byte[1920];
                var result = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try { return tap.read(recorded, 0, recorded.length); }
                    catch (Exception e) { throw new RuntimeException(e); }
                });
                assertEquals(1920, result.get(3, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(0, sent.get());
                assertEquals(1, input.opens.get());
            }
            input.frame();
            await(() -> sent.get() == 1);
            assertEquals(0, input.closes.get());
        } finally { engine.close(); }
        await(() -> input.closes.get() == 1);
    }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(2);
        assertTrue(condition.getAsBoolean(), "Capture worker did not reach the expected state");
    }

    private static final class FakeInput implements LiveVoiceAudioEngine.CaptureInput {
        final AtomicInteger opens = new AtomicInteger(), closes = new AtomicInteger(), flushes = new AtomicInteger(), encoderStarts = new AtomicInteger();
        final java.util.concurrent.LinkedBlockingDeque<byte[]> frames = new java.util.concurrent.LinkedBlockingDeque<>();
        public String device() { return "fake"; }
        public int preferredRate() { return 48_000; }
        public int gain() { return 100; }
        public int threshold() { return -60; }
        public boolean suppression() { return false; }
        public io.github.jaredmdobson.concentus.OpusEncoder encoder() throws Exception {
            encoderStarts.incrementAndGet();
            return LiveVoiceAudioEngine.CaptureInput.super.encoder();
        }
        void frame() {
            batch(1);
        }
        void batch(int count) {
            byte[] pcm = new byte[1920 * count];
            for (int i = 0; i < pcm.length / 2; i++) {
                short sample = (short) (i % 2 == 0 ? 1000 : -1000);
                pcm[i * 2] = (byte) sample; pcm[i * 2 + 1] = (byte) (sample >> 8);
            }
            frames.add(pcm);
        }
        public TargetDataLine open(String device, int rate) {
            opens.incrementAndGet();
            return (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{TargetDataLine.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getFormat" -> new AudioFormat(48_000, 16, 1, true, false);
                        case "available" -> frames.isEmpty() ? 0 : frames.peek().length;
                        case "read" -> {
                            byte[] frame = frames.remove();
                            int count = Math.min((int) args[2], frame.length);
                            System.arraycopy(frame, 0, (byte[]) args[0], (int) args[1], count);
                            if (count < frame.length) frames.addFirst(java.util.Arrays.copyOfRange(frame, count, frame.length));
                            yield count;
                        }
                        case "close" -> { closes.incrementAndGet(); yield null; }
                        case "flush" -> { flushes.incrementAndGet(); frames.clear(); yield null; }
                        case "start", "stop" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
