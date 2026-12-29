package dmmessenger.client.audio;

import dmmessenger.messenger.MicrophoneArbiter;
import dmmessenger.messenger.MicrophoneArbiter.Lease;
import dmmessenger.messenger.MicrophoneGain;
import dmmessenger.messenger.LiveMicrophoneProcessor;
import dmmessenger.messenger.SmoothedMicrophoneLevel;
import dmmessenger.messenger.PlayerVoiceVolumes;
import dmmessenger.messenger.StreamingPcmResampler;
import dmmessenger.messenger.VoicePlaybackPcm;
import dmmessenger.voice.plasmo.PlasmoVoiceClient.AudioFrame;
import dmmessenger.voice.plasmo.PlasmoVoiceClient.StreamEnd;
import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusDecoder;
import io.github.jaredmdobson.concentus.OpusEncoder;
import io.github.jaredmdobson.concentus.OpusPacketInfo;

import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/** Live mono Opus audio. Device operations and codec work run exclusively on two bounded workers. */
public final class LiveVoiceAudioEngine implements AutoCloseable {
    private static final int RATE = 48_000;
    private static final int SAMPLES = RATE / 50;
    private static final int MAX_SPEAKERS = 32;
    private static final int MAX_TRACKED_PLAYERS = 1_024;
    private static final int MAX_VOLUMES = PlayerVoiceVolumes.MAX_PLAYERS;
    private static final int MAX_RETIRED = 128;
    private static final long FRAME_NS = TimeUnit.MILLISECONDS.toNanos(20);
    private static final long IDLE_NS = TimeUnit.SECONDS.toNanos(5);
    private static final long SPEECH_HANGOVER_NS = TimeUnit.MILLISECONDS.toNanos(220);

    private final Consumer<byte[]> sendAudio;
    private final Runnable endAudio;
    interface CaptureInput {
        String device();
        int preferredRate();
        TargetDataLine open(String device, int rate) throws Exception;
        default int gain() { return VoiceAudioEngine.get().liveMicGainPercent(); }
        default int threshold() { return VoiceAudioEngine.get().liveMicThresholdDb(); }
        default boolean suppression() { return VoiceAudioEngine.get().liveNoiseSuppression(); }
        default OpusEncoder encoder() throws Exception { return warmEncoder(); }
    }
    private static final CaptureInput SYSTEM_INPUT = new CaptureInput() {
        public String device() { return VoiceAudioEngine.get().selectedInputDevice(); }
        public int preferredRate() { return VoiceAudioEngine.get().selectedInputSampleRate(); }
        public TargetDataLine open(String device, int rate) throws Exception {
            return (TargetDataLine) VoiceAudioEngine.openLine(true, device, rate, 80);
        }
    };
    private final CaptureInput captureInput;
    private enum CaptureMode { OFF, MONITOR, TRANSMIT }
    private volatile CaptureMode captureMode = CaptureMode.OFF;
    private volatile long captureRevision;
    private final Object state = new Object();
    private final Map<UUID, Speaker> speakers = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, Boolean> retiredSources = new LinkedHashMap<>();
    private final LinkedHashMap<UUID, Integer> volumes = new LinkedHashMap<>(16, .75F, true);
    private final Thread captureWorker;
    private final Thread playbackWorker;
    private volatile Map<UUID, Float> spatialDistances = Map.of();
    private volatile Set<UUID> speakingPlayers = Set.of();
    private volatile boolean closed;
    private volatile boolean transmitting;
    private volatile long lastAudibleInput;
    private volatile boolean captureFailed;
    private volatile double inputLevelDb = Double.NaN;
    private volatile long inputLevelUpdated;
    private volatile long generation;
    private record VoiceScope(UUID id, Set<UUID> speakers, boolean hearProximity) {
        VoiceScope { speakers = Set.copyOf(speakers); }
        boolean allows(UUID scope, UUID player) {
            if (id != null && scope == null) return hearProximity;
            return Objects.equals(id, scope) && (id == null || speakers.contains(player));
        }
    }
    private volatile VoiceScope voiceScope = new VoiceScope(null, Set.of(), false);
    private volatile String lastError = "";
    private volatile String suppressionError = "";

    public LiveVoiceAudioEngine(Consumer<byte[]> sendAudio, Runnable endAudio) {
        this(sendAudio, endAudio, true);
    }
    LiveVoiceAudioEngine(Consumer<byte[]> sendAudio, Runnable endAudio, boolean startWorkers) {
        this(sendAudio, endAudio, startWorkers, SYSTEM_INPUT);
    }
    LiveVoiceAudioEngine(Consumer<byte[]> sendAudio, Runnable endAudio, boolean startWorkers, CaptureInput captureInput) {
        this.captureInput = Objects.requireNonNull(captureInput);
        this.sendAudio = Objects.requireNonNull(sendAudio, "sendAudio");
        this.endAudio = Objects.requireNonNull(endAudio, "endAudio");
        captureWorker = worker(this::captureLoop, "dm-live-capture");
        playbackWorker = worker(this::playbackLoop, "dm-live-playback");
        if (startWorkers) { captureWorker.start(); playbackWorker.start(); }
    }

    private static Thread worker(Runnable action, String name) {
        Thread thread = new Thread(action, name);
        thread.setDaemon(true);
        return thread;
    }

    /** Never opens a device, waits for input or runs an encoder on the calling thread. */
    public void setTransmitting(boolean value) {
        setCaptureMode(value, false);
    }

    /** Changes network transmission only. Capture remains warm in every mode, including lost focus. */
    public void setCaptureMode(boolean transmit, boolean monitor) {
        if (closed) return;
        CaptureMode next = transmit ? CaptureMode.TRANSMIT : monitor ? CaptureMode.MONITOR : CaptureMode.OFF;
        synchronized (state) {
            if (next != captureMode) {
                captureRevision++;
                captureMode = next;
                if (next != CaptureMode.TRANSMIT) { transmitting = false; lastAudibleInput = 0; }
            }
        }
        LockSupport.unpark(captureWorker);
    }

    public double inputLevelDb() {
        return System.nanoTime() - inputLevelUpdated < TimeUnit.MILLISECONDS.toNanos(300)
                ? inputLevelDb : Double.NaN;
    }

    public boolean transmitting() { return transmitting; }
    public boolean speaking() {
        long last = lastAudibleInput;
        return transmitting && captureMode == CaptureMode.TRANSMIT && last != 0
                && System.nanoTime() - last < TimeUnit.MILLISECONDS.toNanos(200);
    }

    public String lastError() { return lastError; }
    public String suppressionError() { return suppressionError; }
    public Set<UUID> speakingPlayers() { return speakingPlayers; }
    public void setConversationScope(UUID id, Set<UUID> speakers) {
        setConversationScope(id, speakers, false);
    }
    public void setConversationScope(UUID id, Set<UUID> speakers, boolean hearProximity) {
        var next = new VoiceScope(id, id == null ? Set.of() : speakers, id != null && hearProximity);
        if (next.equals(voiceScope)) return;
        synchronized (state) {
            voiceScope = next;
            generation++;
            this.speakers.clear(); retiredSources.clear(); speakingPlayers = Set.of();
        }
        LockSupport.unpark(captureWorker); LockSupport.unpark(playbackWorker);
    }

    /** Distances in blocks from a game-thread world snapshot; unknown players are silent. */
    public void setSpatialDistances(Map<UUID, Float> distances) {
        var bounded = new LinkedHashMap<UUID, Float>();
        for (var entry : distances.entrySet()) {
            if (bounded.size() == MAX_TRACKED_PLAYERS) break;
            Float distance = entry.getValue();
            if (entry.getKey() != null && distance != null && Float.isFinite(distance) && distance >= 0) {
                bounded.put(entry.getKey(), distance);
            }
        }
        spatialDistances = Map.copyOf(bounded);
    }

    public void setPlayerVolume(UUID playerId, int percent) {
        Objects.requireNonNull(playerId, "playerId");
        synchronized (state) {
            volumes.put(playerId, VoicePlaybackPcm.clampVolume(percent));
            while (volumes.size() > MAX_VOLUMES) volumes.remove(volumes.keySet().iterator().next());
        }
    }

    public boolean receive(AudioFrame frame) { return receive(frame, false); }

    public boolean receive(AudioFrame frame, boolean groupAudio) {
        if (closed || frame == null || frame.sourcePlayerId() == null || frame.sourceSessionId() == null) return false;
        byte[] opus = frame.opus();
        if (opus == null || opus.length == 0 || opus.length > 1_275 || frame.sequence() < 0) return false;
        synchronized (state) {
            if (closed || retiredSources.containsKey(frame.sourceSessionId())
                    || !voiceScope.allows(frame.conversationScopeId(), frame.sourcePlayerId())) return false;
            Speaker speaker = speakers.get(frame.sourceSessionId());
            if (speaker == null) {
                Iterator<Speaker> iterator = speakers.values().iterator();
                while (iterator.hasNext()) {
                    Speaker old = iterator.next();
                    if (old.playerId.equals(frame.sourcePlayerId())) {
                        retire(old.sourceId);
                        iterator.remove();
                    }
                }
                if (speakers.size() >= MAX_SPEAKERS) return false;
                speaker = new Speaker(frame.sourcePlayerId(), frame.sourceSessionId(), frame.conversationScopeId());
                speakers.put(frame.sourceSessionId(), speaker);
            } else if (!speaker.playerId.equals(frame.sourcePlayerId())) return false;
            long now = System.nanoTime();
            if (speaker.buffer.offer(frame.sequence(), opus, now, frame.distance(), groupAudio)) speaker.lastReceived = now;
        }
        LockSupport.unpark(playbackWorker);
        return true;
    }

    public void end(StreamEnd end) {
        if (end == null) return;
        synchronized (state) {
            if (!voiceScope.allows(end.conversationScopeId(), end.sourcePlayerId())) return;
            Speaker speaker = speakers.get(end.sourceSessionId());
            if (speaker != null && speaker.playerId.equals(end.sourcePlayerId())) speaker.buffer.end(end.sequence());
        }
    }

    /** Invalidates pending work without joining workers or touching audio devices on this thread. */
    public void reset() {
        inputLevelDb = Double.NaN;
        lastAudibleInput = 0;
        captureFailed = false;
        synchronized (state) {
            captureMode = CaptureMode.OFF;
            captureRevision++;
            generation++;
            speakers.clear();
            retiredSources.clear();
            spatialDistances = Map.of();
            speakingPlayers = Set.of();
        }
        LockSupport.unpark(captureWorker);
        LockSupport.unpark(playbackWorker);
    }

    @Override public void close() {
        closed = true;
        reset();
    }

    private void retire(UUID sourceId) {
        retiredSources.put(sourceId, true);
        while (retiredSources.size() > MAX_RETIRED) retiredSources.remove(retiredSources.keySet().iterator().next());
    }

    private void captureLoop() {
        while (!closed) {
            boolean started = false;
            TargetDataLine line = null;
            WarmMicrophoneCapture.Source warmSource = null;
            LiveMicrophoneProcessor microphoneProcessor = null;
            var lease = MicrophoneArbiter.tryAcquire(MicrophoneArbiter.Owner.LIVE);
            if (lease == null) {
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
                continue;
            }
            try {
                String device = captureInput.device();
                int preferredRate = captureInput.preferredRate();
                line = captureInput.open(device, preferredRate);
                if (closed) continue;
                int hardwareRate = Math.round(line.getFormat().getSampleRate());
                var resampler = new StreamingPcmResampler(hardwareRate, RATE);
                var microphoneGain = new MicrophoneGain(RATE);
                microphoneProcessor = new LiveMicrophoneProcessor(RATE);
                var meter = new SmoothedMicrophoneLevel();
                // Load and exercise Concentus while idle, not after the first PTT press.
                OpusEncoder encoder = captureInput.encoder();
                long codecGeneration = generation, codecRevision = captureRevision;
                line.start();
                warmSource = WarmMicrophoneCapture.openSource(device, preferredRate, hardwareRate);
                captureFailed = false;
                lastError = "";
                byte[] raw = new byte[hardwareRate / 50 * 2];
                short[] pcm = new short[SAMPLES];
                byte[] encoded = new byte[1_275];
                int position = 0;
                long frameGeneration = generation, frameRevision = captureRevision;
                while (!closed && device.equals(captureInput.device()) && preferredRate == captureInput.preferredRate()) {
                    boolean changed = codecGeneration != generation || codecRevision != captureRevision;
                    if (changed || started && (captureMode != CaptureMode.TRANSMIT || warmSource.recording())) {
                        if (started) endAudio.run();
                        started = false; transmitting = false;
                        encoder.resetState();
                        codecGeneration = generation; codecRevision = captureRevision;
                    }
                    int available = line.available();
                    if (available < 2) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
                        continue;
                    }
                    // Hardware backlog is discarded instead of sending delayed voice in a burst.
                    if (available > raw.length * 3 && !warmSource.recording()) {
                        // Some Windows drivers deliver an entire 80 ms hardware batch. Flushing
                        // every batch above 60 ms discards even its newest audio indefinitely.
                        int discard = (available - raw.length) & ~1;
                        while (discard > 0 && !closed) {
                            int dropped = line.read(raw, 0, Math.min(raw.length, discard));
                            if (dropped <= 0) throw new LineUnavailableException("Microphone backlog unavailable");
                            discard -= dropped;
                        }
                        position = 0;
                        available = line.available();
                        if (available < 2) continue;
                    }
                    if (position == 0) { frameGeneration = generation; frameRevision = captureRevision; }
                    int count = line.read(raw, position, Math.min(raw.length - position, available & ~1));
                    if (count <= 0) throw new LineUnavailableException("Microphone stopped delivering PCM");
                    position += count;
                    if (position != raw.length) continue;
                    position = 0;
                    warmSource.offer(raw);
                    byte[] converted = resampler.process(raw);
                    for (int i = 0; i < SAMPLES; i++) pcm[i] = (short) ((converted[i * 2] & 255) | converted[i * 2 + 1] << 8);
                    // RNNoise keeps its model warm even while PTT is released or the window is minimized.
                    microphoneProcessor.suppressNoise(pcm, captureInput.suppression());
                    suppressionError = microphoneProcessor.suppressionError();
                    microphoneGain.apply(pcm, captureInput.gain());
                    inputLevelDb = meter.update(pcm, RATE);
                    inputLevelUpdated = System.nanoTime();
                    boolean speaking = microphoneProcessor.processGate(pcm, captureInput.threshold());
                    // Idle PCM is discarded: no history, encoding, or network traffic while PTT is released.
                    if (captureMode != CaptureMode.TRANSMIT || warmSource.recording()
                            || frameGeneration != generation || frameRevision != captureRevision) continue;
                    int length = encoder.encode(pcm, 0, SAMPLES, encoded, 0, encoded.length);
                    synchronized (state) {
                        if (!closed && captureMode == CaptureMode.TRANSMIT && frameGeneration == generation
                                && frameRevision == captureRevision && !warmSource.recording()) {
                            sendAudio.accept(Arrays.copyOf(encoded, length));
                            started = true; transmitting = true;
                            lastAudibleInput = speaking ? System.nanoTime() : 0;
                        }
                    }
                }
            } catch (Exception error) {
                if (!closed) {
                    lastError = "Живой голос: не удалось открыть выбранный микрофон или передать звук. Проверьте устройство и частоту в настройках.";
                    captureFailed = true;
                }
            } finally {
                if (warmSource != null) warmSource.close();
                if (microphoneProcessor != null) microphoneProcessor.close();
                closeLine(line);
                lease.close();
                transmitting = false;
                inputLevelDb = Double.NaN;
                lastAudibleInput = 0;
                if (started && !closed) {
                    try { endAudio.run(); }
                    catch (RuntimeException error) { lastError = "Не удалось завершить передачу голоса."; }
                }
            }
            if (captureFailed && !closed) LockSupport.parkNanos(TimeUnit.SECONDS.toNanos(1));
        }
    }

    private static OpusEncoder warmEncoder() throws Exception {
        var encoder = new OpusEncoder(RATE, 1, OpusApplication.OPUS_APPLICATION_VOIP);
        encoder.setBitrate(48_000); encoder.setUseVBR(false); encoder.setComplexity(5);
        short[] silence = new short[SAMPLES]; byte[] packet = new byte[1_275];
        for (int i = 0; i < 3; i++) encoder.encode(silence, 0, SAMPLES, packet, 0, packet.length);
        encoder.resetState();
        return encoder;
    }

    private void playbackLoop() {
        SourceDataLine output = null;
        StreamingPcmResampler resampler = null;
        String device = "";
        int preferredRate = -1;
        long outputGeneration = -1;
        long nextTick = System.nanoTime();
        long lastAudio = 0;
        long nextOutputAttempt = 0;
        while (!closed) {
            long now = System.nanoTime();
            if (now < nextTick) {
                LockSupport.parkNanos(nextTick - now);
                continue;
            }
            long session = generation;
            String wantedDevice = VoiceAudioEngine.get().selectedOutputDevice();
            int wantedRate = VoiceAudioEngine.get().selectedOutputSampleRate();
            boolean settingsChanged = !device.equals(wantedDevice) || preferredRate != wantedRate;
            if (output != null && (session != outputGeneration || settingsChanged)) {
                closeLine(output);
                output = null;
                nextOutputAttempt = 0;
            }
            if (settingsChanged) nextOutputAttempt = 0;
            device = wantedDevice;
            preferredRate = wantedRate;
            // Wait before taking/decoding a frame. A temporarily full device buffer
            // must not turn a valid network frame into an audio dropout.
            if (output != null) {
                try {
                    int frameBytes = Math.round(output.getFormat().getSampleRate()) / 50 * 2;
                    if (output.available() < frameBytes) {
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
                        continue;
                    }
                } catch (RuntimeException error) {
                    closeLine(output);
                    output = null;
                }
            }
            nextTick = nextPlaybackTick(nextTick, now);
            List<DecodeWork> work = takeFrames(now);
            float[] mixed = new float[SAMPLES];
            Set<UUID> active = new HashSet<>();
            Set<UUID> talking = new HashSet<>();
            Map<UUID, Float> distances = spatialDistances;
            for (DecodeWork item : work) {
                Speaker speaker = item.speaker;
                try {
                    byte[] data = item.frame.opus;
                    if (OpusPacketInfo.getNumEncodedChannels(data, 0) != 1
                            || OpusPacketInfo.getNumSamples(data, 0, data.length, RATE) != SAMPLES) continue;
                    if (speaker.decoder == null) speaker.decoder = new OpusDecoder(RATE, 1);
                    short[] pcm = new short[SAMPLES];
                    if (speaker.decoder.decode(data, 0, data.length, pcm, 0, SAMPLES, false) != SAMPLES) continue;
                    synchronized (state) {
                        if (speakers.get(speaker.sourceId) != speaker) continue;
                    }
                    if (!voiceScope.allows(speaker.scopeId, speaker.playerId)) continue;
                    float gain = playbackGain(speaker.scopeId, distances.get(speaker.playerId), item.frame.distance, item.frame.groupAudio)
                            * item.volume / 100F;
                    speaker.lastRadius = item.frame.distance;
                    speaker.lastGroupAudio = item.frame.groupAudio;
                    if (gain <= 0) continue;
                    active.add(speaker.playerId);
                    // This gate only drives the HUD. Silent Opus frames still reach the mixer.
                    if (audibleSpeech(pcm, gain)) speaker.lastSpeech = now;
                    for (int i = 0; i < SAMPLES; i++) mixed[i] += pcm[i] * gain;
                } catch (Exception ignored) {
                    // A malformed frame affects this source only, never the mixer worker.
                    speaker.decoder = null;
                }
            }
            int globalVolume = VoiceAudioEngine.get().outputVolume();
            synchronized (state) {
                if (generation != session || closed) continue;
                if (globalVolume > 0) for (Speaker speaker : speakers.values()) {
                    if (speaker.lastSpeech != 0 && now - speaker.lastSpeech < SPEECH_HANGOVER_NS
                            && voiceScope.allows(speaker.scopeId, speaker.playerId)
                            && volumes.getOrDefault(speaker.playerId, 100) > 0
                            && playbackGain(speaker.scopeId, distances.get(speaker.playerId), speaker.lastRadius, speaker.lastGroupAudio) > 0) {
                        talking.add(speaker.playerId);
                    }
                }
                speakingPlayers = Set.copyOf(talking);
            }
            if (active.isEmpty() || globalVolume == 0) {
                if (output != null && now - lastAudio > TimeUnit.MILLISECONDS.toNanos(500)) {
                    closeLine(output);
                    output = null;
                }
                if (output == null) continue;
            }
            try {
                if (output == null) {
                    if (now < nextOutputAttempt) continue;
                    output = (SourceDataLine) VoiceAudioEngine.openLine(false, wantedDevice, wantedRate, 80);
                    outputGeneration = session;
                    resampler = new StreamingPcmResampler(RATE, Math.round(output.getFormat().getSampleRate()));
                    if (generation != session || closed) { closeLine(output); output = null; continue; }
                    // A small device lead absorbs timer wakeup jitter without changing
                    // the speech rate. Starting an empty line causes periodic underruns.
                    byte[] lead = resampler.process(new byte[SAMPLES * 4]);
                    int frameBytes = Math.round(output.getFormat().getSampleRate()) / 50 * 2;
                    if (output.available() >= lead.length + frameBytes) output.write(lead, 0, lead.length);
                    output.start();
                }
                byte[] pcm = resampler.process(mixPcm(mixed, globalVolume));
                // This worker is the only writer; capacity was reserved before decoding.
                if (generation != session || closed) { closeLine(output); output = null; continue; }
                output.write(pcm, 0, pcm.length);
                if (!active.isEmpty() && globalVolume != 0) lastAudio = now;
            } catch (Exception error) {
                closeLine(output);
                output = null;
                nextOutputAttempt = now + TimeUnit.SECONDS.toNanos(5);
                lastError = "Живой голос: выбранный вывод недоступен. Проверьте устройство и частоту в настройках.";
            }
        }
        closeLine(output);
        speakingPlayers = Set.of();
    }

    private List<DecodeWork> takeFrames(long now) {
        List<DecodeWork> work = new ArrayList<>(MAX_SPEAKERS);
        synchronized (state) {
            Iterator<Speaker> iterator = speakers.values().iterator();
            while (iterator.hasNext()) {
                Speaker speaker = iterator.next();
                if (now - speaker.lastReceived > IDLE_NS) { iterator.remove(); continue; }
                EncodedFrame frame = speaker.buffer.poll(now);
                if (frame != null) work.add(new DecodeWork(speaker, frame, volumes.getOrDefault(speaker.playerId, 100)));
            }
        }
        return work;
    }

    static byte[] mixPcm(float[] mixed, int percent) {
        byte[] pcm = new byte[mixed.length * 2];
        float volume = VoicePlaybackPcm.clampVolume(percent) / 100F;
        for (int i = 0; i < mixed.length; i++) {
            int sample = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(mixed[i] * volume)));
            pcm[i * 2] = (byte) sample;
            pcm[i * 2 + 1] = (byte) (sample >> 8);
        }
        return pcm;
    }

    static long nextPlaybackTick(long previous, long now) {
        // Keep the cadence tied to the previous deadline, not the actual (often late)
        // wakeup. After a long stall resume live audio rather than catch up in a burst.
        return now - previous >= FRAME_NS * 3 ? now + FRAME_NS : previous + FRAME_NS;
    }

    static float spatialGain(Float distance, short radius) {
        return distance == null || !Float.isFinite(distance) || distance < 0 || radius <= 0
                ? 0F : Math.max(0F, 1F - distance / radius);
    }
    static float playbackGain(UUID authorizedScope, Float distance, short radius) {
        return playbackGain(authorizedScope, distance, radius, false);
    }
    static float playbackGain(UUID authorizedScope, Float distance, short radius, boolean groupAudio) {
        return authorizedScope == null && !groupAudio ? spatialGain(distance, radius) : 1F;
    }

    static boolean audibleSpeech(short[] pcm, float gain) {
        // About -48 dBFS after distance/player attenuation; reject codec silence and noise floor.
        return gain > 0 && LiveMicrophoneProcessor.levelDb(pcm) + 20 * Math.log10(gain) >= -48;
    }

    private static void closeLine(DataLine line) {
        if (line == null) return;
        try { line.stop(); } catch (Exception ignored) { }
        try { line.flush(); } catch (Exception ignored) { }
        try { line.close(); } catch (Exception ignored) { }
    }

    private static final class Speaker {
        final UUID playerId;
        final UUID sourceId;
        final UUID scopeId;
        final FrameBuffer buffer = new FrameBuffer();
        long lastReceived;
        long lastSpeech;
        short lastRadius;
        boolean lastGroupAudio;
        // Decoder is created/accessed exclusively by the one playback worker.
        OpusDecoder decoder;
        Speaker(UUID playerId, UUID sourceId, UUID scopeId) { this.playerId = playerId; this.sourceId = sourceId; this.scopeId = scopeId; }
    }

    record EncodedFrame(long sequence, byte[] opus, long receivedAt, short distance, boolean groupAudio) { }
    private record DecodeWork(Speaker speaker, EncodedFrame frame, int volume) { }

    /** Bounded live jitter buffer: discard old/duplicate frames, never replay a delayed backlog. */
    static final class FrameBuffer {
        private static final int LIMIT = 6;
        private static final long MAX_AGE = TimeUnit.MILLISECONDS.toNanos(160);
        private static final long START_DELAY = TimeUnit.MILLISECONDS.toNanos(40);
        private final ArrayDeque<EncodedFrame> frames = new ArrayDeque<>(LIMIT);
        private long lastSequence = -1;
        private long endedSequence = -1;
        private boolean playing;

        boolean offer(long sequence, byte[] opus, long receivedAt) {
            return offer(sequence, opus, receivedAt, (short) 32);
        }

        boolean offer(long sequence, byte[] opus, long receivedAt, short distance) {
            return offer(sequence, opus, receivedAt, distance, false);
        }

        boolean offer(long sequence, byte[] opus, long receivedAt, short distance, boolean groupAudio) {
            if (sequence < 0 || sequence <= lastSequence || sequence <= endedSequence) return false;
            lastSequence = sequence;
            if (frames.size() == LIMIT) frames.removeFirst();
            frames.addLast(new EncodedFrame(sequence, opus.clone(), receivedAt, distance, groupAudio));
            return true;
        }

        EncodedFrame poll(long now) {
            while (!frames.isEmpty() && now - frames.peekFirst().receivedAt > MAX_AGE) {
                frames.removeFirst();
                playing = false;
            }
            if (frames.isEmpty()) { playing = false; return null; }
            if (!playing) {
                if (now - frames.peekFirst().receivedAt < START_DELAY) return null;
                playing = true;
            }
            return frames.pollFirst();
        }

        void end(long sequence) { endedSequence = Math.max(endedSequence, sequence); }
        int size() { return frames.size(); }
    }
}
