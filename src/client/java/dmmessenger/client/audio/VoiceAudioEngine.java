package dmmessenger.client.audio;

import dmmessenger.DMMessenger;
import dmmessenger.messenger.PcmResampler;
import dmmessenger.messenger.VoiceMessageCodec;
import dmmessenger.messenger.VoicePlaybackPcm;
import dmmessenger.messenger.MicrophoneArbiter;
import dmmessenger.messenger.MicrophoneArbiter.Lease;
import dmmessenger.messenger.MicrophoneGain;
import dmmessenger.messenger.LiveMicrophoneProcessor;
import dmmessenger.messenger.RecordedMicrophoneProcessor;
import dmmessenger.network.VoiceSendPayload;
import dmmessenger.client.DMMessengerClient;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Push-to-record audio. Encoding, decoding and resampling never run on the render thread. */
public final class VoiceAudioEngine {
    public static final long PREVIEW_ID = -999L;
    private static final List<Integer> SAMPLE_RATES = List.of(16_000, 24_000, 44_100, 48_000);
    private static final int CACHED_VOICES = 64;
    private static final int CACHED_VOICE_BYTES = 16 * 1024 * 1024;
    private static final int PENDING_VOICES = 64;
    private static final long PENDING_TTL_NS = TimeUnit.SECONDS.toNanos(10);
    private static final int CACHED_WAVEFORMS = 256;
    private static final int WAVEFORM_BINS = 128;
    private static final int QUEUED_WAVEFORMS = 8;
    private static final float[] EMPTY_WAVEFORM = new float[0];
    private static final long OUTPUT_POLL_NS = TimeUnit.MILLISECONDS.toNanos(5);
    private static final long OUTPUT_STALL_NS = TimeUnit.SECONDS.toNanos(1);
    private static final ScheduledThreadPoolExecutor RECORDING_STOP_WORKER = recordingStopWorker();
    private static final VoiceAudioEngine INSTANCE = new VoiceAudioEngine();

    private final Map<Long, byte[]> voiceCache = new LinkedHashMap<>(16, 0.75F, true);
    private final LinkedHashMap<Long, Long> pendingRequests = new LinkedHashMap<>();
    private final LinkedHashMap<Long, float[]> waveformCache = new LinkedHashMap<>(16, 0.75F, true);
    private final Map<Long, WaveformJob> waveformJobs = new LinkedHashMap<>();
    private final ThreadPoolExecutor waveformWorker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(QUEUED_WAVEFORMS), work -> daemon(work, "dm-messenger-voice-waveform"));
    private int cachedVoiceBytes;
    private PendingPlayback pendingPlayback;
    private Thread playbackWorker;
    private volatile long cacheGeneration;

    private static final class Recording {
        final TargetDataLine line;
        final int rate;
        final int maxBytes;
        final MicrophoneArbiter.Lease microphoneLease;
        final WarmMicrophoneCapture.Tap tap;
        final boolean noiseSuppression;
        final long started = System.nanoTime();
        volatile boolean stopped;
        volatile boolean cancelled;
        volatile boolean encoding;
        final WarmMicrophoneCapture.ReleaseTail releaseTail = new WarmMicrophoneCapture.ReleaseTail(
                this::finishRelease, VoiceAudioEngine::scheduleRecordingRelease);

        Recording(TargetDataLine line, int seconds, MicrophoneArbiter.Lease microphoneLease, boolean noiseSuppression) {
            this.line = line;
            this.microphoneLease = microphoneLease;
            this.tap = null;
            this.noiseSuppression = noiseSuppression;
            this.rate = Math.round(line.getFormat().getSampleRate());
            this.maxBytes = seconds * rate * 2;
        }
        Recording(WarmMicrophoneCapture.Tap tap, int seconds, boolean noiseSuppression) {
            this.line = null; this.microphoneLease = null; this.tap = tap;
            this.noiseSuppression = noiseSuppression;
            this.rate = tap.rate(); this.maxBytes = seconds * rate * 2;
        }
        void stopCapture() {
            if (tap != null) tap.stop();
            if (line != null) line.close();
        }
        private synchronized void finishRelease() {
            if (cancelled || stopped || encoding) return;
            stopped = true;
            stopCapture();
        }
    }

    private static final class Playback {
        final long voiceId;
        final byte[] encoded;
        final String device;
        final int rate;
        volatile boolean paused;
        volatile Seek seek;
        volatile Position position;

        Playback(long voiceId, byte[] encoded, String device, int rate, float fraction) {
            this.voiceId = voiceId;
            this.encoded = encoded;
            this.device = device;
            this.rate = rate;
            this.seek = new Seek(fraction);
        }
    }

    private record Seek(float fraction) { }
    private record PendingPlayback(long voiceId, float fraction, boolean resumeAfterSeek) { }
    private record CompletedPlayback(long voiceId, int durationMs) { }

    private record Position(Seek seek, int frame, int totalFrames, int rate) {
        int frameAt(Seek requested) {
            return seek == requested ? frame : VoicePlaybackPcm.seekFrame(totalFrames, requested.fraction());
        }

        int millisecondsAt(Seek requested) {
            int currentFrame = frameAt(requested);
            long numerator = currentFrame * 1000L;
            if (currentFrame == totalFrames) numerator += rate - 1;
            return (int) (numerator / rate);
        }
    }

    private final class WaveformJob implements Runnable {
        final long voiceId;
        final byte[] encoded;
        final long generation = cacheGeneration;
        volatile boolean cancelled;

        WaveformJob(long voiceId, byte[] encoded) {
            this.voiceId = voiceId;
            this.encoded = encoded;
        }

        private boolean obsolete() {
            return cancelled || generation != cacheGeneration;
        }

        @Override
        public void run() {
            try {
                byte[] pcm = VoiceMessageCodec.decode(encoded, this::obsolete).pcm();
                if (obsolete()) return;
                float[] peaks = VoicePlaybackPcm.waveform(pcm, WAVEFORM_BINS);
                synchronized (VoiceAudioEngine.this) {
                    if (!obsolete()) storeWaveform(voiceId, peaks);
                }
            } finally {
                synchronized (VoiceAudioEngine.this) {
                    waveformJobs.remove(voiceId, this);
                }
            }
        }
    }

    private volatile Recording recording;
    private volatile Playback playback;
    private volatile CompletedPlayback completedPlayback;
    private volatile byte[] previewEncoded;
    private volatile int previewDurationMs;
    private volatile String lastError = "";
    private volatile String selectedInputDevice = "";
    private volatile String selectedOutputDevice = "";
    private volatile int inputSampleRate = 48_000;
    private volatile int outputSampleRate = 48_000;
    private volatile int outputVolume = 100;
    private volatile int liveMicGainPercent = MicrophoneGain.DEFAULT_PERCENT;
    private volatile int liveMicThresholdDb = LiveMicrophoneProcessor.DEFAULT_THRESHOLD_DB;
    private volatile boolean liveNoiseSuppression;
    private volatile boolean liveVoiceToggleMode;
    private volatile int actualInputSampleRate;
    private volatile int actualOutputSampleRate;
    private volatile String selectedTheme = "DARK";
    private volatile String selectedLanguage = "auto";
    private volatile int messengerSidebarWidth = -1;
    private volatile int messengerBackgroundTransparency;
    private long devicesCheckedAt;
    private List<String> inputDevices = List.of();
    private List<String> outputDevices = List.of();

    private VoiceAudioEngine() { loadDevicePrefs(); }
    public static VoiceAudioEngine get() { return INSTANCE; }

    private static Thread daemon(Runnable work, String name) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        return thread;
    }

    private static ScheduledThreadPoolExecutor recordingStopWorker() {
        var executor = new ScheduledThreadPoolExecutor(1, work -> daemon(work, "dm-voice-recording-stop"));
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    private static Runnable scheduleRecordingRelease(Runnable action, long delayNanos) {
        var task = RECORDING_STOP_WORKER.schedule(action, delayNanos, TimeUnit.NANOSECONDS);
        return () -> task.cancel(false);
    }

    public synchronized boolean startRecording(int maxSeconds) {
        if (recording != null) return false;
        int seconds = Math.max(1, Math.min(300, maxSeconds));
        var tap = WarmMicrophoneCapture.tryRecord(selectedInputDevice, inputSampleRate, seconds);
        if (tap != null) {
            stopPlayback(); discardPreview(); lastError = "";
            var session = new Recording(tap, seconds, liveNoiseSuppression);
            recording = session; actualInputSampleRate = session.rate;
            daemon(() -> record(session), "dm-messenger-voice-rec").start();
            return true;
        }
        var microphoneLease = MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.RECORDING);
        if (microphoneLease == null) {
            lastError = "Микрофон запускается или занят другой записью. Повторите запись через мгновение.";
            return false;
        }
        stopPlayback();
        discardPreview();
        lastError = "";
        try {
            TargetDataLine mic = (TargetDataLine) openLine(true, selectedInputDevice, inputSampleRate);
            Recording session = new Recording(mic, seconds, microphoneLease, liveNoiseSuppression);
            recording = session;
            actualInputSampleRate = session.rate;
            mic.start();
            daemon(() -> record(session), "dm-messenger-voice-rec").start();
            return true;
        } catch (Exception e) {
            Recording session = recording;
            if (session != null) session.line.close();
            microphoneLease.close();
            recording = null;
            lastError = "Не удалось открыть выбранный микрофон. Проверьте устройство и частоту в настройках.";
            DMMessenger.LOGGER.warn("Cannot open voice microphone", e);
            return false;
        }
    }

    private void record(Recording session) {
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        try {
            byte[] buffer = new byte[2048];
            while (!session.stopped && !session.cancelled && pcm.size() < session.maxBytes) {
                int wanted = Math.min(buffer.length, session.maxBytes - pcm.size());
                int read = session.tap != null ? session.tap.read(buffer, 0, wanted) : session.line.read(buffer, 0, wanted);
                if (read <= 0) break;
                pcm.write(buffer, 0, read);
            }
        } catch (Exception e) {
            if (!session.stopped && !session.cancelled) {
                lastError = "Запись прервана: микрофон недоступен.";
                session.cancelled = true;
                DMMessenger.LOGGER.warn("Voice capture failed", e);
            }
        } finally {
            synchronized (session) {
                session.encoding = true;
                session.stopped = true;
                session.releaseTail.close();
            }
            if (session.tap != null) session.tap.close();
            if (session.line != null) {
                try { session.line.stop(); } catch (Exception ignored) { }
                try { session.line.close(); } catch (Exception ignored) { }
            }
            if (session.microphoneLease != null) session.microphoneLease.close();
        }
        try {
            if (session.cancelled || pcm.size() < 2) return;
            byte[] raw = pcm.toByteArray();
            var processed = RecordedMicrophoneProcessor.process(raw, session.rate, session.noiseSuppression, () -> session.cancelled);
            raw = processed.pcm();
            int codecRate = processed.sampleRate();
            if (!processed.error().isEmpty() && !session.cancelled) {
                lastError = "RNNoise недоступен: запись сохранена без шумоподавления.";
                DMMessenger.LOGGER.warn("Voice-message noise suppression unavailable: {}", processed.error());
            }
            if (codecRate == 44_100) {
                raw = PcmResampler.resample(raw, codecRate, 48_000, () -> session.cancelled);
                codecRate = 48_000;
            }
            if (session.cancelled) return;
            byte[] encoded = VoiceMessageCodec.encode(raw, codecRate);
            if (encoded.length == 0) throw new IllegalArgumentException("Empty encoded recording");
            int durationMs = VoiceMessageCodec.durationMs(encoded);
            synchronized (this) {
                if (recording == session && !session.cancelled) {
                    previewDurationMs = durationMs;
                    previewEncoded = encoded;
                }
            }
        } catch (Exception e) {
            if (!session.cancelled) {
                lastError = "Не удалось обработать запись голоса.";
                DMMessenger.LOGGER.warn("Voice encoding failed", e);
            }
        } finally {
            synchronized (this) {
                if (recording == session) recording = null;
            }
        }
    }

    public void stopRecording() {
        Recording session = recording;
        if (session == null) return;
        synchronized (session) {
            if (recording != session || session.stopped || session.cancelled || session.encoding) return;
            // Keep collecting actual microphone samples for the shared release tail, then unblock the read.
            session.releaseTail.request();
        }
    }

    public synchronized void cancelRecording() {
        Recording session = recording;
        if (session != null) {
            synchronized (session) {
                session.cancelled = true;
                session.stopped = true;
                session.releaseTail.close();
            }
            if (session.tap != null) session.tap.cancel();
            session.stopCapture();
            recording = null;
        }
        if (isPlaying(PREVIEW_ID)) stopPlayback();
        discardPreview();
    }

    public synchronized void clearPreview() {
        stopPlayback();
        discardPreview();
    }

    private void discardPreview() {
        previewEncoded = null;
        previewDurationMs = 0;
        if (completedPlayback != null && completedPlayback.voiceId() == PREVIEW_ID) completedPlayback = null;
        waveformCache.remove(PREVIEW_ID);
        cancelWaveform(PREVIEW_ID);
    }

    private static boolean usableAudio(byte[] audio) {
        return audio != null && audio.length > 0 && audio.length <= VoiceSendPayload.MAX_BYTES;
    }

    public synchronized void cacheVoice(long voiceId, byte[] audio) {
        expireRequests();
        pendingRequests.remove(voiceId);
        if (pendingPlayback != null && pendingPlayback.voiceId() == voiceId) pendingPlayback = null;
        if (!usableAudio(audio)) return;
        byte[] previous = voiceCache.put(voiceId, audio);
        if (previous != null) cachedVoiceBytes -= previous.length;
        cachedVoiceBytes += audio.length;
        while (voiceCache.size() > CACHED_VOICES || cachedVoiceBytes > CACHED_VOICE_BYTES) {
            var oldest = voiceCache.entrySet().iterator();
            cachedVoiceBytes -= oldest.next().getValue().length;
            oldest.remove();
        }
    }

    public synchronized void receiveVoice(long voiceId, byte[] audio) {
        expireRequests();
        PendingPlayback requested = pendingPlayback;
        cacheVoice(voiceId, audio);
        if (requested != null && requested.voiceId() == voiceId) {
            if (Float.isNaN(requested.fraction())) play(voiceId, audio);
            else seek(voiceId, audio, requested.fraction(), requested.resumeAfterSeek());
        } else {
            prepareWaveform(voiceId, audio);
        }
    }

    public synchronized byte[] cachedVoice(long voiceId) {
        return voiceCache.get(voiceId);
    }

    public synchronized boolean isPending(long voiceId) {
        expireRequests();
        return pendingRequests.containsKey(voiceId);
    }

    public synchronized int pendingCount() {
        expireRequests();
        return pendingRequests.size();
    }

    public void markPending(long voiceId) {
        markPending(voiceId, true);
    }

    public synchronized void markPending(long voiceId, boolean playOnArrival) {
        trackRequest(voiceId);
        if (playOnArrival) pendingPlayback = new PendingPlayback(voiceId, Float.NaN, true);
    }

    public synchronized void markPendingSeek(long voiceId, float fraction) {
        markPendingSeek(voiceId, fraction, isPlaying(voiceId) && !isPaused(voiceId));
    }

    public synchronized void markPendingSeek(long voiceId, float fraction, boolean resumeAfterSeek) {
        trackRequest(voiceId);
        pendingPlayback = new PendingPlayback(voiceId, VoicePlaybackPcm.seekFraction(fraction), resumeAfterSeek);
    }

    private void trackRequest(long voiceId) {
        expireRequests();
        pendingRequests.putIfAbsent(voiceId, System.nanoTime());
        if (pendingRequests.size() > PENDING_VOICES) pendingRequests.remove(pendingRequests.keySet().iterator().next());
        expirePlaybackRequest();
    }

    private void expireRequests() {
        long now = System.nanoTime();
        var oldest = pendingRequests.entrySet().iterator();
        while (oldest.hasNext() && now - oldest.next().getValue() >= PENDING_TTL_NS) {
            oldest.remove();
        }
        expirePlaybackRequest();
    }

    private void expirePlaybackRequest() {
        if (pendingPlayback != null && !pendingRequests.containsKey(pendingPlayback.voiceId())) {
            pendingPlayback = null;
        }
    }

    public synchronized void prepareWaveform(long voiceId, byte[] encoded) {
        if (!usableAudio(encoded) || (voiceId == PREVIEW_ID && previewEncoded != encoded)
                || waveformCache.containsKey(voiceId) || waveformJobs.containsKey(voiceId)
                || isPlaying(voiceId) || waveformWorker.getQueue().remainingCapacity() == 0) return;
        WaveformJob job = new WaveformJob(voiceId, encoded);
        waveformJobs.put(voiceId, job);
        try {
            waveformWorker.execute(job);
        } catch (RejectedExecutionException e) {
            waveformJobs.remove(voiceId);
        }
    }

    /** Returns cached peaks which callers should treat as read-only. */
    public synchronized float[] waveform(long voiceId) {
        return waveformCache.getOrDefault(voiceId, EMPTY_WAVEFORM);
    }

    private void storeWaveform(long voiceId, float[] peaks) {
        waveformCache.put(voiceId, peaks);
        if (waveformCache.size() > CACHED_WAVEFORMS) waveformCache.remove(waveformCache.keySet().iterator().next());
    }

    private void cancelWaveform(long voiceId) {
        WaveformJob job = waveformJobs.remove(voiceId);
        if (job != null) {
            job.cancelled = true;
            waveformWorker.remove(job);
        }
    }

    public synchronized void play(long voiceId, byte[] encoded) {
        if (!usableAudio(encoded)) return;
        pendingPlayback = null;
        Playback current = playback;
        if (current != null && current.voiceId == voiceId) {
            current.paused = !current.paused;
        } else {
            startPlayback(voiceId, encoded, 0F, false);
        }
        LockSupport.unpark(playbackWorker);
    }

    public synchronized void seek(long voiceId, byte[] encoded, float fraction) {
        seek(voiceId, encoded, fraction, isPlaying(voiceId) && !isPaused(voiceId));
    }

    /** Keep the playback mode captured when the user began scrubbing, even after a download. */
    public synchronized void seek(long voiceId, byte[] encoded, float fraction, boolean resumeAfterSeek) {
        float target = VoicePlaybackPcm.seekFraction(fraction);
        Playback current = playback;
        if (current != null && current.voiceId == voiceId) {
            current.paused = !resumeAfterSeek;
            current.seek = new Seek(target);
        } else {
            if (!usableAudio(encoded)) return;
            startPlayback(voiceId, encoded, target, !resumeAfterSeek);
        }
        pendingPlayback = null;
        LockSupport.unpark(playbackWorker);
    }

    private void startPlayback(long voiceId, byte[] encoded, float fraction, boolean paused) {
        cancelWaveform(voiceId);
        completedPlayback = null;
        Playback session = new Playback(voiceId, encoded, selectedOutputDevice, outputSampleRate, fraction);
        session.paused = paused;
        playback = session;
        lastError = "";
        if (playbackWorker == null) {
            playbackWorker = daemon(this::runPlayback, "dm-messenger-voice-play");
            playbackWorker.start();
        }
    }

    private void runPlayback() {
        while (true) {
            Playback session;
            synchronized (this) {
                session = playback;
                if (session == null) {
                    playbackWorker = null;
                    return;
                }
            }
            play(session);
        }
    }

    private void play(Playback session) {
        try {
            VoiceMessageCodec.Decoded decoded = VoiceMessageCodec.decode(session.encoded, () -> playback != session);
            if (playback != session) return;
            publishWaveform(session, decoded.pcm());
            if (decoded.pcm().length == 0) throw new IllegalArgumentException("Invalid voice recording");
            int sourceFrames = decoded.pcm().length / 2;
            Seek initialSeek = session.seek;
            session.position = new Position(initialSeek, VoicePlaybackPcm.seekFrame(sourceFrames, initialSeek.fraction()),
                    sourceFrames, decoded.sampleRate());
            if (initialSeek.fraction() == 1F && completePlayback(session, initialSeek, session.position)) return;
            if (playback != session) return;
            try (SourceDataLine out = (SourceDataLine) openLine(false, session.device, session.rate)) {
                if (playback != session) return;
                int actualRate = Math.round(out.getFormat().getSampleRate());
                actualOutputSampleRate = actualRate;
                byte[] pcm = PcmResampler.resample(decoded.pcm(), decoded.sampleRate(), actualRate, () -> playback != session);
                if (playback != session) return;
                // Rate conversion can round a sub-frame recording down to zero output frames.
                if (pcm.length == 0) pcm = decoded.pcm();
                try {
                    stream(session, out, pcm, actualRate);
                } finally {
                    out.stop();
                    out.flush();
                }
            }
        } catch (Exception e) {
            synchronized (this) {
                if (playback != session) return;
                lastError = "Не удалось воспроизвести голосовое. Проверьте устройство вывода и частоту.";
                DMMessenger.LOGGER.warn("Voice playback failed", e);
            }
        } finally {
            synchronized (this) {
                if (playback == session) playback = null;
            }
        }
    }

    private void publishWaveform(Playback session, byte[] pcm) {
        synchronized (this) {
            if (playback != session || waveformCache.containsKey(session.voiceId)) return;
        }
        float[] peaks = VoicePlaybackPcm.waveform(pcm, WAVEFORM_BINS);
        synchronized (this) {
            if (playback == session) storeWaveform(session.voiceId, peaks);
        }
    }

    private synchronized boolean completePlayback(Playback session, Seek seek, Position position) {
        if (playback != session || session.seek != seek || session.paused) return false;
        completedPlayback = new CompletedPlayback(session.voiceId, position.millisecondsAt(seek));
        playback = null;
        return true;
    }

    private void stream(Playback session, SourceDataLine out, byte[] pcm, int rate) throws IOException {
        byte[] buffer = new byte[rate / 100 * 2];
        int total = pcm.length / 2;
        Seek applied = null;
        boolean running = false;
        long baseline = 0;
        int first = 0;
        int submitted = 0;
        int heard = 0;
        long lastAdvance = System.nanoTime();
        while (playback == session) {
            Seek requested = session.seek;
            if (requested != applied) {
                if (running) out.stop();
                if (applied != null) out.flush();
                running = false;
                baseline = out.getLongFramePosition();
                first = VoicePlaybackPcm.seekFrame(total, requested.fraction());
                submitted = heard = first;
                applied = requested;
                session.position = new Position(applied, heard, total, rate);
            }
            boolean paused = session.paused;
            if (paused && running) {
                out.stop();
                running = false;
            }
            int currentFrame = VoicePlaybackPcm.audibleFrame(first, submitted, baseline, out.getLongFramePosition());
            long now = System.nanoTime();
            if (currentFrame > heard) {
                heard = currentFrame;
                lastAdvance = now;
                session.position = new Position(applied, heard, total, rate);
            }
            if (!paused && heard == total) {
                if (completePlayback(session, applied, session.position)) return;
            } else if (!paused) {
                if (!running) {
                    out.start();
                    running = true;
                    lastAdvance = now;
                }
                // Bounded writes keep pause, seek and cancellation responsive even when the line is full.
                int length = Math.min(Math.min(out.available(), buffer.length) & ~1, (total - submitted) * 2);
                if (length > 0) {
                    VoicePlaybackPcm.copyAtVolume(pcm, submitted * 2, buffer, length, outputVolume);
                    if (playback == session && session.seek == applied && !session.paused) {
                        int written = out.write(buffer, 0, length);
                        submitted += written / 2;
                        if (written > 0) continue;
                    }
                }
                // Waiting on rendered frames also handles the tail while leaving pause and seek interruptible.
                if (now - lastAdvance > OUTPUT_STALL_NS && playback == session && session.seek == applied && !session.paused) {
                    if (submitted == total && out.available() >= out.getBufferSize()) {
                        Position end = new Position(applied, total, total, rate);
                        if (completePlayback(session, applied, end)) return;
                    } else {
                        throw new IOException("Audio output stopped advancing");
                    }
                }
            }
            LockSupport.parkNanos(OUTPUT_POLL_NS);
        }
    }

    public synchronized void stopPlayback() {
        playback = null;
        completedPlayback = null;
        pendingPlayback = null;
        LockSupport.unpark(playbackWorker);
    }

    public boolean isRecording() {
        Recording session = recording;
        return session != null && !session.stopped;
    }
    public boolean isEncoding() {
        Recording session = recording;
        return session != null && (session.stopped || session.encoding);
    }
    public int recordingElapsedMs() {
        Recording session = recording;
        return session == null ? 0 : (int) ((System.nanoTime() - session.started) / 1_000_000L);
    }
    public boolean hasPreview() { return previewEncoded != null && previewEncoded.length > 0; }
    public byte[] previewEncoded() { return previewEncoded; }
    public int previewDurationMs() { return previewDurationMs; }
    public String lastError() { return lastError; }
    public boolean isPlaying(long voiceId) {
        Playback session = playback;
        return session != null && session.voiceId == voiceId;
    }
    public boolean isPaused(long voiceId) {
        Playback session = playback;
        return session != null && session.voiceId == voiceId && session.paused;
    }
    public float progress(long voiceId) {
        Playback session = playback;
        if (session != null && session.voiceId == voiceId) {
            Position position = session.position;
            Seek requested = session.seek;
            return position == null ? requested.fraction() : (float) position.frameAt(requested) / position.totalFrames();
        }
        CompletedPlayback completed = completedPlayback;
        return completed != null && completed.voiceId() == voiceId ? 1F : 0F;
    }

    public int positionMs(long voiceId) {
        Playback session = playback;
        if (session != null && session.voiceId == voiceId) {
            Position position = session.position;
            return position == null ? 0 : position.millisecondsAt(session.seek);
        }
        CompletedPlayback completed = completedPlayback;
        return completed != null && completed.voiceId() == voiceId ? completed.durationMs() : 0;
    }

    public synchronized void reset() {
        cancelRecording();
        stopPlayback();
        cacheGeneration++;
        waveformWorker.getQueue().clear();
        waveformJobs.clear();
        waveformCache.clear();
        voiceCache.clear();
        cachedVoiceBytes = 0;
        pendingRequests.clear();
        lastError = "";
    }

    private static AudioFormat format(int rate) { return new AudioFormat(rate, 16, 1, true, false); }

    private static Mixer selectedMixer(String name) throws LineUnavailableException {
        if (name.isEmpty()) return null;
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            if (info.getName().equals(name)) return AudioSystem.getMixer(info);
        }
        throw new LineUnavailableException("Selected audio device is no longer available: " + name);
    }

    private static DataLine.Info lineInfo(boolean input, int rate) {
        return new DataLine.Info(input ? TargetDataLine.class : SourceDataLine.class, format(rate));
    }

    private static DataLine openLine(boolean input, String device, int preferredRate) throws LineUnavailableException {
        return openLine(input, device, preferredRate, input ? 0 : 60);
    }

    /** Shared device/rate fallback; live streams request a bounded hardware buffer. */
    static DataLine openLine(boolean input, String device, int preferredRate, int bufferMillis) throws LineUnavailableException {
        Mixer mixer = selectedMixer(device);
        LinkedHashSet<Integer> candidates = new LinkedHashSet<>();
        if (SAMPLE_RATES.contains(preferredRate)) candidates.add(preferredRate);
        candidates.addAll(List.of(48_000, 44_100, 24_000, 16_000));
        Exception last = null;
        for (int rate : candidates) {
            DataLine.Info info = lineInfo(input, rate);
            DataLine line = null;
            try {
                if (!(mixer == null ? AudioSystem.isLineSupported(info) : mixer.isLineSupported(info))) continue;
                line = (DataLine) (mixer == null ? AudioSystem.getLine(info) : mixer.getLine(info));
                if (input && bufferMillis <= 0) ((TargetDataLine) line).open(format(rate));
                else if (input) ((TargetDataLine) line).open(format(rate), rate * 2 * bufferMillis / 1000);
                else ((SourceDataLine) line).open(format(rate), rate * 2 * bufferMillis / 1000);
                return line;
            } catch (Exception e) {
                last = e;
                if (line != null) line.close();
            }
        }
        LineUnavailableException failure = new LineUnavailableException("No supported PCM audio format on selected device");
        if (last != null) failure.initCause(last);
        throw failure;
    }

    public synchronized List<String> listInputDevices() { refreshDevices(); return inputDevices; }
    public synchronized List<String> listOutputDevices() { refreshDevices(); return outputDevices; }

    private void refreshDevices() {
        long now = System.nanoTime();
        if (now - devicesCheckedAt < 1_000_000_000L) return;
        devicesCheckedAt = now;
        List<String> inputs = new ArrayList<>();
        List<String> outputs = new ArrayList<>();
        for (Mixer.Info info : AudioSystem.getMixerInfo()) {
            try {
                Mixer mixer = AudioSystem.getMixer(info);
                if (SAMPLE_RATES.stream().anyMatch(rate -> mixer.isLineSupported(lineInfo(true, rate)))) inputs.add(info.getName());
                if (SAMPLE_RATES.stream().anyMatch(rate -> mixer.isLineSupported(lineInfo(false, rate)))) outputs.add(info.getName());
            } catch (Exception ignored) { }
        }
        inputDevices = List.copyOf(inputs);
        outputDevices = List.copyOf(outputs);
    }

    private static List<Integer> supportedRates(boolean input, String device) {
        try {
            Mixer mixer = selectedMixer(device);
            return SAMPLE_RATES.stream().filter(rate -> mixer == null
                    ? AudioSystem.isLineSupported(lineInfo(input, rate)) : mixer.isLineSupported(lineInfo(input, rate))).toList();
        } catch (Exception e) { return List.of(); }
    }

    public List<Integer> supportedInputSampleRates() { return supportedRates(true, selectedInputDevice); }
    public List<Integer> supportedOutputSampleRates() { return supportedRates(false, selectedOutputDevice); }
    public String selectedInputDevice() { return selectedInputDevice; }
    public String selectedOutputDevice() { return selectedOutputDevice; }
    public int selectedInputSampleRate() { return inputSampleRate; }
    public int selectedOutputSampleRate() { return outputSampleRate; }
    public int outputVolume() { return outputVolume; }
    public int liveMicGainPercent() { return liveMicGainPercent; }
    public int liveMicThresholdDb() { return liveMicThresholdDb; }
    public boolean liveNoiseSuppression() { return liveNoiseSuppression; }
    public boolean liveVoiceToggleMode() { return liveVoiceToggleMode; }
    public int actualInputSampleRate() { return actualInputSampleRate; }
    public int actualOutputSampleRate() { return actualOutputSampleRate; }
    public String selectedTheme() { return selectedTheme; }
    public String selectedLanguage() { return selectedLanguage; }
    public int messengerSidebarWidth() { return messengerSidebarWidth; }
    public int messengerBackgroundTransparency() { return messengerBackgroundTransparency; }

    private static int validRate(int rate) { return rate == 0 || SAMPLE_RATES.contains(rate) ? rate : 48_000; }
    public void setInputSampleRate(int rate) { inputSampleRate = validRate(rate); saveDevicePrefs(); }
    public void setOutputSampleRate(int rate) { outputSampleRate = validRate(rate); saveDevicePrefs(); }
    public void setOutputVolume(int percent) {
        previewOutputVolume(percent);
        saveDevicePrefs();
    }
    public void previewOutputVolume(int percent) {
        outputVolume = VoicePlaybackPcm.clampVolume(percent);
    }
    public void setLiveMicGainPercent(int percent) {
        previewLiveMicGainPercent(percent);
        saveDevicePrefs();
    }
    public void previewLiveMicGainPercent(int percent) { liveMicGainPercent = MicrophoneGain.clampPercent(percent); }
    public void previewLiveMicThresholdDb(int db) {
        liveMicThresholdDb = LiveMicrophoneProcessor.clampThreshold(db);
    }
    public void setLiveMicThresholdDb(int db) { previewLiveMicThresholdDb(db); saveDevicePrefs(); }
    public void setLiveNoiseSuppression(boolean enabled) { liveNoiseSuppression = enabled; saveDevicePrefs(); }
    public void setLiveVoiceToggleMode(boolean toggle) {
        liveVoiceToggleMode = toggle;
        saveDevicePrefs();
    }
    public void setMessengerBackgroundTransparency(int percent) {
        messengerBackgroundTransparency = Math.max(0, Math.min(100, percent)); saveDevicePrefs();
    }
    public void setMessengerSidebarWidth(int width) { messengerSidebarWidth = width; saveDevicePrefs(); }
    public void setSelectedTheme(String theme) { selectedTheme = theme != null ? theme : "DARK"; saveDevicePrefs(); }
    public void setSelectedLanguage(String language) {
        selectedLanguage = List.of("auto", "ru", "en").contains(language == null ? "" : language) ? language : "auto";
        saveDevicePrefs();
    }
    public void setSelectedInputDevice(String name) { selectedInputDevice = name != null ? name : ""; saveDevicePrefs(); }
    public void setSelectedOutputDevice(String name) { selectedOutputDevice = name != null ? name : ""; saveDevicePrefs(); }

    private Path prefsPath() { return (DMMessengerClient.platform() == null ? Path.of("config") : DMMessengerClient.platform().configDirectory()).resolve("dm-messenger.properties"); }

    private static int intPref(Properties props, String key, int fallback) {
        try { return Integer.parseInt(props.getProperty(key, Integer.toString(fallback))); }
        catch (NumberFormatException e) { return fallback; }
    }

    private void loadDevicePrefs() {
        try {
            Path path = prefsPath();
            if (!Files.exists(path)) return;
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(path)) { props.load(in); }
            selectedInputDevice = props.getProperty("input", "");
            selectedOutputDevice = props.getProperty("output", "");
            inputSampleRate = validRate(intPref(props, "inputSampleRate", 48_000));
            outputSampleRate = validRate(intPref(props, "outputSampleRate", 48_000));
            outputVolume = VoicePlaybackPcm.clampVolume(intPref(props, "outputVolume", 100));
            liveMicGainPercent = MicrophoneGain.clampPercent(intPref(props, "liveMicGainPercent", MicrophoneGain.DEFAULT_PERCENT));
            liveMicThresholdDb = LiveMicrophoneProcessor.clampThreshold(
                    intPref(props, "liveMicThresholdDb", LiveMicrophoneProcessor.DEFAULT_THRESHOLD_DB));
            liveNoiseSuppression = Boolean.parseBoolean(props.getProperty("liveNoiseSuppression", "false"));
            liveVoiceToggleMode = Boolean.parseBoolean(props.getProperty("liveVoiceToggleMode", "false"));
            String language = props.getProperty("language", "auto");
            selectedLanguage = List.of("auto", "ru", "en").contains(language) ? language : "auto";
            String storedTheme = props.getProperty("theme", "DARK");
            boolean legacyTheme = !"2".equals(props.getProperty("themeSchema"));
            selectedTheme = legacyTheme ? switch (storedTheme) {
                case "LIGHT" -> "BRIGHT_LIGHT";
                case "SOFT_LIGHT" -> "LIGHT";
                default -> storedTheme;
            } : storedTheme;
            messengerSidebarWidth = intPref(props, "messengerSidebarWidth", -1);
            messengerBackgroundTransparency = Math.max(0, Math.min(100, intPref(props, "messengerBackgroundTransparency", 0)));
            if (legacyTheme) saveDevicePrefs();
        } catch (Exception e) { DMMessenger.LOGGER.warn("Cannot load client audio settings", e); }
    }

    private synchronized void saveDevicePrefs() {
        try {
            Properties props = new Properties();
            // Preserve preferences owned by other client components.
            if (Files.exists(prefsPath())) {
                try (InputStream in = Files.newInputStream(prefsPath())) { props.load(in); }
            }
            props.setProperty("input", selectedInputDevice);
            props.setProperty("output", selectedOutputDevice);
            props.setProperty("inputSampleRate", Integer.toString(inputSampleRate));
            props.setProperty("outputSampleRate", Integer.toString(outputSampleRate));
            props.setProperty("outputVolume", Integer.toString(outputVolume));
            props.setProperty("liveMicGainPercent", Integer.toString(liveMicGainPercent));
            props.setProperty("liveMicThresholdDb", Integer.toString(liveMicThresholdDb));
            props.setProperty("liveNoiseSuppression", Boolean.toString(liveNoiseSuppression));
            props.setProperty("liveVoiceToggleMode", Boolean.toString(liveVoiceToggleMode));
            props.setProperty("theme", selectedTheme);
            props.setProperty("language", selectedLanguage);
            props.setProperty("themeSchema", "2");
            props.setProperty("messengerSidebarWidth", Integer.toString(messengerSidebarWidth));
            props.setProperty("messengerBackgroundTransparency", Integer.toString(messengerBackgroundTransparency));
            Files.createDirectories(prefsPath().getParent());
            try (OutputStream out = Files.newOutputStream(prefsPath())) { props.store(out, "DM Messenger client settings"); }
        } catch (Exception e) { DMMessenger.LOGGER.warn("Cannot save client audio settings", e); }
    }
}
