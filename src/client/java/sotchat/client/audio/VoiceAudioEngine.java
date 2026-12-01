package sotchat.client.audio;

import net.fabricmc.loader.api.FabricLoader;
import sotchat.SoTChat;
import sotchat.messenger.AdpcmCodec;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client-side audio engine for explicit push-to-record voice messages and playback.
 */
public final class VoiceAudioEngine {
    public static final AudioFormat FORMAT = new AudioFormat(
            AdpcmCodec.SAMPLE_RATE, 16, 1, true, false);
    private static final VoiceAudioEngine INSTANCE = new VoiceAudioEngine();

    private final Map<Long, byte[]> voiceCache = new ConcurrentHashMap<>();
    private final Map<Long, Boolean> pendingRequests = new ConcurrentHashMap<>();

    private final AtomicBoolean recording = new AtomicBoolean(false);
    private volatile long recordingStartMs;
    private volatile int maxRecordMs = 60_000;
    private volatile byte[] previewEncoded;
    private volatile int previewDurationMs;
    private Thread recordThread;
    private TargetDataLine activeMic;

    private final AtomicBoolean playing = new AtomicBoolean(false);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    private volatile long playingVoiceId = Long.MIN_VALUE;
    private volatile int playbackTotalBytes;
    private volatile int playbackPlayedBytes;
    private Thread playThread;

    private volatile String selectedInputDevice = "";
    private volatile String selectedOutputDevice = "";
    private volatile String selectedTheme = "DARK";
    private volatile int messengerSidebarWidth = -1;
    private volatile int messengerBackgroundTransparency;

    private VoiceAudioEngine() {
        loadDevicePrefs();
    }

    public static VoiceAudioEngine get() {
        return INSTANCE;
    }

    public boolean startRecording(int maxSeconds) {
        if (!recording.compareAndSet(false, true)) return false;
        stopPlayback();
        previewEncoded = null;
        previewDurationMs = 0;
        maxRecordMs = Math.max(5_000, maxSeconds * 1000);

        try {
            TargetDataLine line = openTargetLine();
            if (line == null) {
                recording.set(false);
                return false;
            }
            line.open(FORMAT);
            line.start();
            this.activeMic = line;
            this.recordingStartMs = System.currentTimeMillis();

            this.recordThread = new Thread(() -> {
                ByteArrayOutputStream pcm = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                try {
                    while (recording.get()) {
                        if (System.currentTimeMillis() - recordingStartMs >= maxRecordMs) {
                            recording.set(false);
                            break;
                        }
                        int read = line.read(buf, 0, buf.length);
                        if (read > 0) pcm.write(buf, 0, read);
                    }
                } finally {
                    try { line.stop(); } catch (Exception ignored) { }
                    try { line.close(); } catch (Exception ignored) { }
                    activeMic = null;
                }
                byte[] raw = pcm.toByteArray();
                if (raw.length > 0) {
                    int durMs = (int) Math.max(500L, (raw.length * 1000L) / (AdpcmCodec.SAMPLE_RATE * 2L));
                    previewEncoded = AdpcmCodec.encode(raw);
                    previewDurationMs = durMs;
                }
            }, "dm-messenger-voice-rec");
            this.recordThread.setDaemon(true);
            this.recordThread.start();
            return true;
        } catch (Exception e) {
            SoTChat.LOGGER.warn("Не удалось открыть микрофон", e);
            recording.set(false);
            return false;
        }
    }

    public void stopRecording() {
        recording.set(false);
        TargetDataLine mic = this.activeMic;
        if (mic != null) {
            try { mic.stop(); } catch (Exception ignored) { }
        }
        Thread t = this.recordThread;
        if (t != null) {
            try { t.join(500); } catch (InterruptedException ignored) { }
        }
    }

    public void cancelRecording() {
        recording.set(false);
        TargetDataLine mic = this.activeMic;
        if (mic != null) {
            try { mic.stop(); } catch (Exception ignored) { }
        }
        previewEncoded = null;
        previewDurationMs = 0;
    }

    public void clearPreview() {
        stopPlayback();
        previewEncoded = null;
        previewDurationMs = 0;
    }

    public void cacheVoice(long voiceId, byte[] adpcm) {
        pendingRequests.remove(voiceId);
        if (adpcm != null && adpcm.length > 0) {
            voiceCache.put(voiceId, adpcm);
        }
    }

    public byte[] cachedVoice(long voiceId) {
        return voiceCache.get(voiceId);
    }

    public boolean isPending(long voiceId) {
        return pendingRequests.containsKey(voiceId);
    }

    public void markPending(long voiceId) {
        pendingRequests.put(voiceId, Boolean.TRUE);
    }

    public void play(long voiceId, byte[] adpcm) {
        if (playingVoiceId == voiceId && playing.get()) {
            paused.set(!paused.get());
            return;
        }
        stopPlayback();
        byte[] pcm = AdpcmCodec.decode(adpcm);
        if (pcm.length == 0) return;

        playingVoiceId = voiceId;
        playing.set(true);
        paused.set(false);
        playbackTotalBytes = pcm.length;
        playbackPlayedBytes = 0;

        this.playThread = new Thread(() -> {
            try (SourceDataLine out = openSourceLine()) {
                if (out == null) {
                    playing.set(false);
                    return;
                }
                out.open(FORMAT);
                out.start();
                int offset = 0;
                int chunk = 1024;
                while (playing.get() && offset < pcm.length) {
                    if (paused.get()) {
                        Thread.sleep(30);
                        continue;
                    }
                    int len = Math.min(chunk, pcm.length - offset);
                    out.write(pcm, offset, len);
                    offset += len;
                    playbackPlayedBytes = offset;
                }
                if (playing.get()) out.drain();
            } catch (Exception e) {
                SoTChat.LOGGER.warn("Ошибка воспроизведения голосового сообщения", e);
            } finally {
                if (playingVoiceId == voiceId) {
                    playing.set(false);
                    paused.set(false);
                    playingVoiceId = Long.MIN_VALUE;
                    playbackPlayedBytes = 0;
                }
            }
        }, "dm-messenger-voice-play");
        this.playThread.setDaemon(true);
        this.playThread.start();
    }

    public void stopPlayback() {
        playing.set(false);
        paused.set(false);
        playingVoiceId = Long.MIN_VALUE;
        playbackPlayedBytes = 0;
    }

    public boolean isRecording() { return recording.get(); }
    public int recordingElapsedMs() {
        return recording.get() ? (int) (System.currentTimeMillis() - recordingStartMs) : 0;
    }
    public boolean hasPreview() { return previewEncoded != null && previewEncoded.length > 0; }
    public byte[] previewEncoded() { return previewEncoded; }
    public int previewDurationMs() { return previewDurationMs; }

    public boolean isPlaying(long voiceId) { return playing.get() && playingVoiceId == voiceId; }
    public boolean isPaused(long voiceId) { return isPlaying(voiceId) && paused.get(); }
    public float progress(long voiceId) {
        if (!isPlaying(voiceId) || playbackTotalBytes <= 0) return 0.0f;
        return Math.min(1.0f, (float) playbackPlayedBytes / playbackTotalBytes);
    }

    public void reset() {
        cancelRecording();
        stopPlayback();
        voiceCache.clear();
        pendingRequests.clear();
    }

    public List<String> listInputDevices() {
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, FORMAT);
        List<String> list = new ArrayList<>();
        for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
            try {
                if (AudioSystem.getMixer(mi).isLineSupported(info)) {
                    list.add(mi.getName());
                }
            } catch (Exception ignored) { }
        }
        return list;
    }

    public List<String> listOutputDevices() {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, FORMAT);
        List<String> list = new ArrayList<>();
        for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
            try {
                if (AudioSystem.getMixer(mi).isLineSupported(info)) {
                    list.add(mi.getName());
                }
            } catch (Exception ignored) { }
        }
        return list;
    }

    public String selectedInputDevice() { return selectedInputDevice; }
    public String selectedOutputDevice() { return selectedOutputDevice; }
    public String selectedTheme() { return selectedTheme; }
    public int messengerSidebarWidth() { return messengerSidebarWidth; }
    public int messengerBackgroundTransparency() { return messengerBackgroundTransparency; }

    public void setMessengerBackgroundTransparency(int percent) {
        this.messengerBackgroundTransparency = Math.max(0, Math.min(100, percent));
        saveDevicePrefs();
    }

    public void setMessengerSidebarWidth(int width) {
        this.messengerSidebarWidth = width;
        saveDevicePrefs();
    }

    public void setSelectedTheme(String theme) {
        this.selectedTheme = theme != null ? theme : "DARK";
        saveDevicePrefs();
    }

    public void setSelectedInputDevice(String name) {
        this.selectedInputDevice = name != null ? name : "";
        saveDevicePrefs();
    }

    public void setSelectedOutputDevice(String name) {
        this.selectedOutputDevice = name != null ? name : "";
        saveDevicePrefs();
    }

    private TargetDataLine openTargetLine() throws Exception {
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, FORMAT);
        String chosen = this.selectedInputDevice;
        if (chosen != null && !chosen.isEmpty()) {
            for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
                if (mi.getName().equals(chosen)) {
                    Mixer mixer = AudioSystem.getMixer(mi);
                    if (mixer.isLineSupported(info)) {
                        return (TargetDataLine) mixer.getLine(info);
                    }
                }
            }
        }
        return AudioSystem.isLineSupported(info) ? (TargetDataLine) AudioSystem.getLine(info) : null;
    }

    private SourceDataLine openSourceLine() throws Exception {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, FORMAT);
        String chosen = this.selectedOutputDevice;
        if (chosen != null && !chosen.isEmpty()) {
            for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
                if (mi.getName().equals(chosen)) {
                    Mixer mixer = AudioSystem.getMixer(mi);
                    if (mixer.isLineSupported(info)) {
                        return (SourceDataLine) mixer.getLine(info);
                    }
                }
            }
        }
        return AudioSystem.isLineSupported(info) ? (SourceDataLine) AudioSystem.getLine(info) : null;
    }

    private Path prefsPath() {
        return FabricLoader.getInstance().getConfigDir().resolve("dm-messenger.properties");
    }

    private void loadDevicePrefs() {
        try {
            Path p = prefsPath();
            Path legacy = p.resolveSibling("sotchat-audio.properties");
            if (!Files.exists(p) && Files.isRegularFile(legacy)) Files.copy(legacy, p);
            if (!Files.exists(p)) return;
            Properties props = new Properties();
            try (InputStream in = Files.newInputStream(p)) {
                props.load(in);
            }
            this.selectedInputDevice = props.getProperty("input", "");
            this.selectedOutputDevice = props.getProperty("output", "");
            String storedTheme = props.getProperty("theme", "DARK");
            boolean legacyTheme = !"2".equals(props.getProperty("themeSchema"));
            this.selectedTheme = legacyTheme ? switch (storedTheme) {
                case "LIGHT" -> "BRIGHT_LIGHT";
                case "SOFT_LIGHT" -> "LIGHT";
                default -> storedTheme;
            } : storedTheme;
            try {
                this.messengerSidebarWidth = Integer.parseInt(props.getProperty("messengerSidebarWidth", "-1"));
            } catch (NumberFormatException ignored) {
                this.messengerSidebarWidth = -1;
            }
            try {
                this.messengerBackgroundTransparency = Math.max(0, Math.min(100,
                        Integer.parseInt(props.getProperty("messengerBackgroundTransparency", "0"))));
            } catch (NumberFormatException ignored) {
                this.messengerBackgroundTransparency = 0;
            }
            if (legacyTheme) saveDevicePrefs();
        } catch (Exception ignored) { }
    }

    private void saveDevicePrefs() {
        try {
            Properties props = new Properties();
            props.setProperty("input", selectedInputDevice != null ? selectedInputDevice : "");
            props.setProperty("output", selectedOutputDevice != null ? selectedOutputDevice : "");
            props.setProperty("theme", selectedTheme != null ? selectedTheme : "DARK");
            props.setProperty("themeSchema", "2");
            props.setProperty("messengerSidebarWidth", Integer.toString(messengerSidebarWidth));
            props.setProperty("messengerBackgroundTransparency", Integer.toString(messengerBackgroundTransparency));
            try (OutputStream out = Files.newOutputStream(prefsPath())) {
                props.store(out, "DM Messenger client settings");
            }
        } catch (Exception ignored) { }
    }
}
