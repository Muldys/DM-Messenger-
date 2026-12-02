package dmmessenger.client.audio;

import net.fabricmc.loader.api.FabricLoader;
import dmmessenger.DMMessenger;
import dmmessenger.messenger.PcmResampler;
import dmmessenger.messenger.VoiceMessageCodec;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

/** Push-to-record audio. Encoding, decoding and resampling never run on the render thread. */
public final class VoiceAudioEngine {
    private static final List<Integer> SAMPLE_RATES = List.of(16_000, 24_000, 44_100, 48_000);
    private static final VoiceAudioEngine INSTANCE = new VoiceAudioEngine();
    private final Map<Long, byte[]> voiceCache = new ConcurrentHashMap<>();
    private final Map<Long, Boolean> pendingRequests = new ConcurrentHashMap<>();

    private static final class Recording {
        final TargetDataLine line;
        final int rate;
        final int maxBytes;
        final long started = System.nanoTime();
        volatile boolean stopped;
        volatile boolean cancelled;
        volatile boolean encoding;

        Recording(TargetDataLine line, int seconds) {
            this.line = line;
            this.rate = Math.round(line.getFormat().getSampleRate());
            this.maxBytes = seconds * rate * 2;
        }
    }

    private static final class Playback {
        final long voiceId;
        volatile boolean stopped;
        volatile boolean paused;
        volatile SourceDataLine line;
        volatile int totalBytes;
        volatile int playedBytes;

        Playback(long voiceId) { this.voiceId = voiceId; }
    }

    private volatile Recording recording;
    private volatile Playback playback;
    private volatile byte[] previewEncoded;
    private volatile int previewDurationMs;
    private volatile String lastError = "";
    private volatile String selectedInputDevice = "";
    private volatile String selectedOutputDevice = "";
    private volatile int inputSampleRate = 48_000;
    private volatile int outputSampleRate = 48_000;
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

    public synchronized boolean startRecording(int maxSeconds) {
        if (recording != null) return false;
        stopPlayback();
        previewEncoded = null;
        previewDurationMs = 0;
        lastError = "";
        try {
            TargetDataLine mic = (TargetDataLine) openLine(true, selectedInputDevice, inputSampleRate);
            Recording session = new Recording(mic, Math.max(1, Math.min(300, maxSeconds)));
            recording = session;
            actualInputSampleRate = session.rate;
            mic.start();
            Thread worker = new Thread(() -> record(session), "dm-messenger-voice-rec");
            worker.setDaemon(true);
            worker.start();
            return true;
        } catch (Exception e) {
            Recording session = recording;
            if (session != null) session.line.close();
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
                int read = session.line.read(buffer, 0, wanted);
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
            session.encoding = true;
            session.stopped = true;
            try { session.line.stop(); } catch (Exception ignored) { }
            try { session.line.close(); } catch (Exception ignored) { }
        }
        try {
            if (session.cancelled || pcm.size() < 2) return;
            byte[] raw = pcm.toByteArray();
            int codecRate = session.rate == 44_100 ? 48_000 : session.rate;
            if (codecRate != session.rate) raw = PcmResampler.resample(raw, session.rate, codecRate);
            byte[] encoded = VoiceMessageCodec.encode(raw, codecRate);
            if (encoded.length == 0) throw new IllegalArgumentException("Empty encoded recording");
            synchronized (this) {
                if (recording == session && !session.cancelled) {
                    previewDurationMs = VoiceMessageCodec.durationMs(encoded);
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
        session.stopped = true;
        // Closing unblocks a pending read without waiting for Opus on the render thread.
        session.line.close();
    }

    public synchronized void cancelRecording() {
        Recording session = recording;
        if (session != null) {
            session.cancelled = true;
            session.stopped = true;
            session.line.close();
            recording = null;
        }
        previewEncoded = null;
        previewDurationMs = 0;
    }

    public void clearPreview() {
        stopPlayback();
        previewEncoded = null;
        previewDurationMs = 0;
    }

    public void cacheVoice(long voiceId, byte[] audio) {
        pendingRequests.remove(voiceId);
        if (audio != null && audio.length > 0) voiceCache.put(voiceId, audio);
    }
    public byte[] cachedVoice(long voiceId) { return voiceCache.get(voiceId); }
    public boolean isPending(long voiceId) { return pendingRequests.containsKey(voiceId); }
    public void markPending(long voiceId) { pendingRequests.put(voiceId, Boolean.TRUE); }

    public synchronized void play(long voiceId, byte[] encoded) {
        if (encoded == null || encoded.length == 0) return;
        Playback current = playback;
        if (current != null && current.voiceId == voiceId && !current.stopped) {
            current.paused = !current.paused;
            SourceDataLine line = current.line;
            if (line != null && line.isOpen()) {
                if (current.paused) line.stop(); else line.start();
            }
            return;
        }
        stopPlayback();
        Playback session = new Playback(voiceId);
        playback = session;
        lastError = "";
        String device = selectedOutputDevice;
        int rate = outputSampleRate;
        Thread worker = new Thread(() -> play(session, encoded, device, rate), "dm-messenger-voice-play");
        worker.setDaemon(true);
        worker.start();
    }

    private void play(Playback session, byte[] encoded, String device, int rate) {
        try {
            VoiceMessageCodec.Decoded decoded = VoiceMessageCodec.decode(encoded);
            if (decoded.pcm().length == 0) throw new IllegalArgumentException("Invalid voice recording");
            if (session.stopped) return;
            try (SourceDataLine out = (SourceDataLine) openLine(false, device, rate)) {
                session.line = out;
                if (session.stopped) return;
                int actualRate = Math.round(out.getFormat().getSampleRate());
                actualOutputSampleRate = actualRate;
                byte[] pcm = PcmResampler.resample(decoded.pcm(), decoded.sampleRate(), actualRate);
                session.totalBytes = pcm.length;
                if (!session.paused) out.start();
                int offset = 0;
                while (!session.stopped && offset < pcm.length) {
                    if (session.paused) { Thread.sleep(20); continue; }
                    int written = out.write(pcm, offset, Math.min(2048, pcm.length - offset));
                    if (written <= 0) break;
                    offset += written;
                    session.playedBytes = (int) Math.min(pcm.length, out.getLongFramePosition() * 2L);
                }
                if (!session.stopped) {
                    // Keep drain interruptible by stopPlayback closing this session's line.
                    out.drain();
                    session.playedBytes = pcm.length;
                }
            }
        } catch (Exception e) {
            if (!session.stopped) {
                lastError = "Не удалось воспроизвести голосовое. Проверьте устройство вывода и частоту.";
                DMMessenger.LOGGER.warn("Voice playback failed", e);
            }
        } finally {
            synchronized (this) {
                if (playback == session) playback = null;
            }
        }
    }

    public synchronized void stopPlayback() {
        Playback session = playback;
        playback = null;
        if (session != null) {
            session.stopped = true;
            SourceDataLine line = session.line;
            if (line != null) { line.stop(); line.flush(); line.close(); }
        }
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
        return session != null && !session.stopped && session.voiceId == voiceId;
    }
    public boolean isPaused(long voiceId) {
        Playback session = playback;
        return session != null && session.voiceId == voiceId && session.paused;
    }
    public float progress(long voiceId) {
        Playback session = playback;
        if (session == null || session.voiceId != voiceId || session.totalBytes == 0) return 0;
        SourceDataLine line = session.line;
        long played = line != null && line.isOpen() ? line.getLongFramePosition() * 2L : session.playedBytes;
        return Math.min(1F, (float) played / session.totalBytes);
    }
    public void reset() {
        cancelRecording();
        stopPlayback();
        voiceCache.clear();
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
                if (input) ((TargetDataLine) line).open(format(rate));
                else ((SourceDataLine) line).open(format(rate));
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
    public int actualInputSampleRate() { return actualInputSampleRate; }
    public int actualOutputSampleRate() { return actualOutputSampleRate; }
    public String selectedTheme() { return selectedTheme; }
    public String selectedLanguage() { return selectedLanguage; }
    public int messengerSidebarWidth() { return messengerSidebarWidth; }
    public int messengerBackgroundTransparency() { return messengerBackgroundTransparency; }

    private static int validRate(int rate) { return rate == 0 || SAMPLE_RATES.contains(rate) ? rate : 48_000; }
    public void setInputSampleRate(int rate) { inputSampleRate = validRate(rate); saveDevicePrefs(); }
    public void setOutputSampleRate(int rate) { outputSampleRate = validRate(rate); saveDevicePrefs(); }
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

    private Path prefsPath() { return FabricLoader.getInstance().getConfigDir().resolve("dm-messenger.properties"); }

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
