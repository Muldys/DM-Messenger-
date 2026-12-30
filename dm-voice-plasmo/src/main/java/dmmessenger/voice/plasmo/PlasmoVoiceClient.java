package dmmessenger.voice.plasmo;

import com.google.common.io.ByteStreams;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.data.audio.capture.VoiceActivation;
import su.plo.voice.proto.data.player.VoicePlayerInfo;
import su.plo.voice.proto.packets.Packet;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.tcp.PacketTcpCodec;
import su.plo.voice.proto.packets.tcp.clientbound.*;
import su.plo.voice.proto.packets.tcp.serverbound.PlayerAudioEndPacket;
import su.plo.voice.proto.packets.tcp.serverbound.PlayerInfoPacket;
import su.plo.voice.proto.packets.tcp.serverbound.PlayerStatePacket;
import su.plo.voice.proto.packets.tcp.serverbound.SourceInfoRequestPacket;
import su.plo.voice.proto.packets.udp.PacketUdpCodec;
import su.plo.voice.proto.packets.udp.bothbound.PingPacket;
import su.plo.voice.proto.packets.udp.clientbound.SourceAudioPacket;
import su.plo.voice.proto.packets.udp.serverbound.PlayerAudioPacket;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Platform-independent DM client for the supported Plasmo live transport, not audio capture or playback. */
public final class PlasmoVoiceClient implements AutoCloseable {
    public record AudioFrame(UUID sourcePlayerId, UUID sourceSessionId, long sequence, short distance, byte[] opus,
                             UUID conversationScopeId) {
        public AudioFrame(UUID sourcePlayerId, UUID sourceSessionId, long sequence, short distance, byte[] opus) {
            this(sourcePlayerId, sourceSessionId, sequence, distance, opus, null);
        }
        public AudioFrame { opus = opus.clone(); }
        @Override public byte[] opus() { return opus.clone(); }
    }
    public record StreamEnd(UUID sourcePlayerId, UUID sourceSessionId, long sequence, UUID conversationScopeId) {
        public StreamEnd(UUID sourcePlayerId, UUID sourceSessionId, long sequence) { this(sourcePlayerId, sourceSessionId, sequence, null); }
    }
    private record VoiceScope(UUID id, Set<UUID> speakers, boolean hearProximity) {
        VoiceScope(UUID id, Set<UUID> speakers) { this(id, speakers, false); }
        VoiceScope { speakers = Set.copyOf(speakers); }
        boolean allows(UUID sourceScope, UUID player) {
            return sourceScope == null && hearProximity || Objects.equals(id, sourceScope) && (id == null || speakers.contains(player));
        }
    }

    private static final int MAX_SOURCES = 256;
    private static final int MAX_MTU = 5_000;
    private static final String PROXIMITY_PERMISSION = "pv.activation.proximity";
    private static final long SECOND = 1_000_000_000L;
    private static final String AUDIO_CIPHER = "AES/CBC/PKCS5Padding";
    private final Consumer<byte[]> tcp;
    private final Consumer<AudioFrame> audio;
    private final Consumer<StreamEnd> end;
    private final Consumer<String> log;
    private final ArrayBlockingQueue<Runnable> commands = new ArrayBlockingQueue<>(256);
    private final Map<UUID, Source> sources = new LinkedHashMap<>(16, .75f, true);
    private final Map<UUID, Long> requests = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();
    private final AtomicLong dropped = new AtomicLong();
    private final Thread worker;
    private volatile DatagramSocket socket;
    private volatile boolean closed, ready, microphoneDisabled, deafened;
    private volatile UUID localPlayer;
    private volatile boolean serverMuted;
    private volatile boolean proximityAvailable = true, proximityPermitted = true;
    private volatile VoiceScope voiceScope = new VoiceScope(null, Set.of());
    private UUID lastActivation = PlasmoPackets.proximityActivationId();
    private KeyPair keyPair;
    private SecretKey audioKey;
    private UUID secret;
    private boolean udpConfirmed, configured, transmitting;
    private int mtu = PlasmoPackets.MTU_SIZE;
    private short distance = 32;
    private long sequence, nextPing, lastReceived;

    /** Callbacks run on the single transport worker; adapters must schedule game-thread work themselves. */
    public PlasmoVoiceClient(Consumer<byte[]> tcp, Consumer<AudioFrame> audio, Consumer<StreamEnd> end,
                            Consumer<String> log) {
        this.tcp = Objects.requireNonNull(tcp);
        this.audio = Objects.requireNonNull(audio);
        this.end = Objects.requireNonNull(end);
        this.log = Objects.requireNonNull(log);
        worker = new Thread(this::run, "dmmessenger-live-client");
        worker.setDaemon(true);
        worker.start();
    }

    public boolean acceptTcp(byte[] payload, String minecraftRemoteHost) {
        if (payload == null || payload.length < 1 || payload.length > 65_536
                || minecraftRemoteHost == null || minecraftRemoteHost.isBlank() || minecraftRemoteHost.length() > 253) {
            dropped.incrementAndGet();
            return false;
        }
        byte[] copy = payload.clone();
        return submit(() -> processTcp(copy, minecraftRemoteHost));
    }

    public boolean ready() { return ready && !closed; }
    public void setLocalPlayer(UUID id) { localPlayer = id; }
    public boolean serverMuted() {
        return serverMuted || voiceScope.id() == null && (!proximityAvailable || !proximityPermitted);
    }
    public long droppedPackets() { return dropped.get(); }
    public void setConversationScope(UUID scopeId, Set<UUID> speakers) {
        setConversationScope(scopeId, speakers, false);
    }
    public void setConversationScope(UUID scopeId, Set<UUID> speakers, boolean hearProximity) {
        var next = new VoiceScope(scopeId, scopeId == null ? Set.of() : speakers, hearProximity);
        if (next.equals(voiceScope)) return;
        voiceScope = next;
        submit(() -> {
            finishTransmission();
            sources.values().removeIf(source -> !voiceScope.allows(source.scope, source.player));
            requests.clear();
        });
    }

    /** Accepts a single mono 48 kHz/20 ms Opus frame. Returns whether it was queued, not delivered. */
    public boolean sendAudio(byte[] opus) {
        if (!ready() || serverMuted() || microphoneDisabled || deafened || opus == null || opus.length < 1 || opus.length > 4096)
            return false;
        byte[] copy = opus.clone();
        VoiceScope capturedScope = voiceScope;
        return submit(() -> {
            if (!ready || serverMuted() || microphoneDisabled || deafened || !capturedScope.equals(voiceScope)) return;
            try {
                UUID activation = capturedScope.id() == null ? PlasmoPackets.proximityActivationId() : capturedScope.id();
                sendUdp(new PlayerAudioPacket(++sequence, encrypt(copy),
                        activation, distance, false));
                lastActivation = activation;
                transmitting = true;
            } catch (IOException | GeneralSecurityException error) { dropped.incrementAndGet(); }
        });
    }

    public void endAudio() { submit(this::finishTransmission); }

    public void setState(boolean microphoneDisabled, boolean deafened) {
        this.microphoneDisabled = microphoneDisabled;
        this.deafened = deafened;
        submit(() -> {
            if (microphoneDisabled || deafened) finishTransmission();
            if (keyPair != null) sendTcp(new PlayerStatePacket(deafened, microphoneDisabled));
        });
    }

    private boolean submit(Runnable command) {
        if (closed || !commands.offer(command)) { dropped.incrementAndGet(); return false; }
        return true;
    }

    private void run() {
        byte[] buffer = new byte[MAX_MTU + 1];
        try {
            while (!closed) {
                if (socket == null) {
                    Runnable command = commands.poll(10, TimeUnit.MILLISECONDS);
                    if (command != null) execute(command);
                }
                for (int i = 0; i < 32; i++) {
                    Runnable command = commands.poll();
                    if (command == null || closed) break;
                    execute(command);
                }
                DatagramSocket active = socket;
                if (active == null || closed) continue;
                var datagram = new DatagramPacket(buffer, buffer.length);
                try {
                    active.receive(datagram);
                    if (datagram.getLength() > mtu) { dropped.incrementAndGet(); continue; }
                    processUdp(Arrays.copyOf(datagram.getData(), datagram.getLength()));
                } catch (SocketTimeoutException ignored) {
                } catch (IOException | GeneralSecurityException | RuntimeException error) {
                    if (!closed) dropped.incrementAndGet();
                }
                tick();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException error) {
            if (!closed) log.accept("Live voice client stopped: " + error.getClass().getSimpleName());
        } finally {
            closed = true;
            resetTransport();
            keyPair = null;
            commands.clear();
        }
    }

    private void execute(Runnable command) {
        try { command.run(); }
        catch (RuntimeException error) { dropped.incrementAndGet(); }
    }

    private void processTcp(byte[] payload, String remoteHost) {
        if (closed) return;
        try {
            var decoded = PacketTcpCodec.decode(ByteStreams.newDataInput(payload), PacketDirection.CLIENT);
            if (decoded.isEmpty()) return;
            Packet<?> packet = decoded.get();
            if (packet instanceof PlayerInfoRequestPacket) {
                resetTransport();
                if (keyPair == null) {
                    var generator = KeyPairGenerator.getInstance("RSA");
                    generator.initialize(2048);
                    keyPair = generator.generateKeyPair();
                }
                sendTcp(new PlayerInfoPacket(PlasmoPackets.MINECRAFT_VERSION, PlasmoPackets.CLIENT_VERSION,
                        keyPair.getPublic().getEncoded(), deafened, microphoneDisabled));
            } else if (packet instanceof ConnectionPacket connection) {
                if (keyPair == null || connection.getPort() < 1 || connection.getPort() > 65535) return;
                resetTransport();
                String host = connection.getIp();
                if (host == null || host.isEmpty() || host.equals("0.0.0.0") || host.equals("::")) host = remoteHost;
                if (host.length() > 253 || host.codePoints().anyMatch(Character::isWhitespace)) return;
                var address = new InetSocketAddress(host, connection.getPort());
                if (address.isUnresolved()) throw new IOException("Unresolved voice server");
                var created = new DatagramSocket();
                try { created.connect(address); created.setSoTimeout(10); }
                catch (RuntimeException | IOException error) { created.close(); throw error; }
                socket = created;
                secret = connection.getSecret();
                lastReceived = System.nanoTime();
                nextPing = 0;
                sendUdp(new PingPacket(address.getHostString(), address.getPort()));
            } else if (packet instanceof ConfigPacket config) {
                configure(config);
            } else if (packet instanceof ConfigPlayerInfoPacket info) {
                updatePermissions(info.getPermissions());
            } else if (packet instanceof ActivationRegisterPacket register) {
                if (PlasmoPackets.proximityActivationId().equals(register.getActivation().getId()))
                    updateProximity(register.getActivation());
            } else if (packet instanceof ActivationUnregisterPacket unregister) {
                if (PlasmoPackets.proximityActivationId().equals(unregister.getActivationId())) {
                    proximityAvailable = false;
                    finishTransmission();
                }
            } else if (packet instanceof PlayerListPacket list) {
                for (VoicePlayerInfo player : list.getPlayers()) updateLocalState(player);
            } else if (packet instanceof PlayerInfoUpdatePacket update) {
                updateLocalState(update.getPlayerInfo());
            } else if (packet instanceof SourceInfoPacket info) {
                if (!(info.getSourceInfo() instanceof PlayerSourceInfo player)
                        || player.isStereo()
                        || player.getDecoderInfo() == null || !"opus".equals(player.getDecoderInfo().getName())) {
                    forgetSource(info.getSourceInfo().getId());
                    return;
                }
                UUID sourceId = player.getId();
                UUID playerId = player.getPlayerInfo().getPlayerId();
                UUID scope = PlasmoPackets.proximityLineId().equals(player.getLineId()) ? null : player.getLineId();
                if (!voiceScope.allows(scope, playerId)) {
                    forgetSource(sourceId);
                    return;
                }
                Source existing = sources.get(sourceId);
                if (existing == null || !existing.player.equals(playerId) || !Objects.equals(existing.scope, scope)) {
                    if (existing != null) notifyEnd(existing, existing.sequence);
                    if (sources.size() >= MAX_SOURCES) {
                        Iterator<Source> oldest = sources.values().iterator();
                        Source removed = oldest.next(); oldest.remove();
                        notifyEnd(removed, removed.sequence);
                    }
                    sources.put(sourceId, new Source(playerId, sourceId, scope));
                }
                requests.remove(sourceId);
            } else if (packet instanceof SourceAudioEndPacket audioEnd) {
                Source source = sources.get(audioEnd.getSourceId());
                if (source != null && audioEnd.getSequenceNumber() > source.sequence) {
                    source.sequence = audioEnd.getSequenceNumber();
                    notifyEnd(source, source.sequence);
                }
            } else if (packet instanceof PlayerDisconnectPacket disconnect) {
                for (var iterator = sources.values().iterator(); iterator.hasNext();) {
                    Source source = iterator.next();
                    if (source.player.equals(disconnect.getPlayerId())) {
                        iterator.remove();
                        notifyEnd(source, source.sequence);
                    }
                }
            }
        } catch (IOException | GeneralSecurityException | RuntimeException error) {
            dropped.incrementAndGet();
        }
    }

    private void configure(ConfigPacket config) throws GeneralSecurityException {
        if (keyPair == null || socket == null) return;
        // A rejected replacement must not leave the previous transport marked ready.
        ready = false;
        configured = false;
        audioKey = null;
        var capture = config.getCaptureInfo();
        var activation = config.getActivations().stream()
                .filter(value -> value.getId().equals(PlasmoPackets.proximityActivationId())).findFirst();
        if (capture.getSampleRate() != PlasmoPackets.SAMPLE_RATE || capture.getMtuSize() < 512
                || capture.getMtuSize() > MAX_MTU || capture.getEncoderInfo() == null
                || !"opus".equals(capture.getEncoderInfo().getName()))
            throw new GeneralSecurityException("Unsupported live voice configuration");
        var encryption = config.getEncryption();
        if (encryption == null || !AUDIO_CIPHER.equals(encryption.getAlgorithm()))
            throw new GeneralSecurityException("Unsupported live voice encryption");
        var wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        wrapper.init(Cipher.DECRYPT_MODE, keyPair.getPrivate());
        byte[] raw = wrapper.doFinal(encryption.getData());
        if (raw.length != 16 && raw.length != 24 && raw.length != 32)
            throw new GeneralSecurityException("Unsupported live voice key size");
        audioKey = new SecretKeySpec(raw, "AES");
        Arrays.fill(raw, (byte) 0);
        mtu = capture.getMtuSize();
        // Native PV filters activations by permission. No proximity activation still allows listening.
        proximityAvailable = false;
        proximityPermitted = true;
        if (activation.isPresent()) updateProximity(activation.get());
        updatePermissions(config.getPermissions());
        configured = true;
        ready = udpConfirmed;
    }

    private void updateProximity(VoiceActivation activation) {
        int requestedDistance = activation.getDefaultDistance();
        proximityAvailable = requestedDistance >= 1 && requestedDistance <= Short.MAX_VALUE
                && activation.getEncoderInfo().map(codec -> "opus".equals(codec.getName())).orElse(true);
        if (proximityAvailable) distance = (short) requestedDistance;
        else finishTransmission();
    }

    private void updatePermissions(Map<String, Boolean> permissions) {
        // Native ConfigPlayerInfo packets are partial updates, not replacement snapshots.
        if (permissions.containsKey(PROXIMITY_PERMISSION))
            proximityPermitted = Boolean.TRUE.equals(permissions.get(PROXIMITY_PERMISSION));
        if (serverMuted()) finishTransmission();
    }

    private void updateLocalState(VoicePlayerInfo info) {
        if (info.getPlayerId().equals(localPlayer)) {
            serverMuted = info.isMuted();
            if (serverMuted) finishTransmission();
        }
    }

    private void processUdp(byte[] payload) throws IOException, GeneralSecurityException {
        if (closed || secret == null) return;
        var packet = PlasmoUdpCodec.decodeThrowing(ByteStreams.newDataInput(payload), PacketDirection.CLIENT);
        if (!secret.equals(packet.getSecret())) return;
        lastReceived = System.nanoTime();
        var value = packet.getPacketUntyped();
        if (value instanceof PingPacket) {
            udpConfirmed = true;
            ready = configured;
            sendUdp(new PingPacket());
            return;
        }
        if (!ready || deafened || !(value instanceof SourceAudioPacket frame) || frame.getDistance() < 1
                || frame.getSequenceNumber() < 0) return;
        Source source = sources.get(frame.getSourceId());
        if (source == null) {
            long now = System.nanoTime();
            Long requested = requests.get(frame.getSourceId());
            if (requested == null || now - requested >= SECOND) {
                if (requests.size() >= MAX_SOURCES) requests.remove(requests.keySet().iterator().next());
                requests.put(frame.getSourceId(), now);
                sendTcp(new SourceInfoRequestPacket(frame.getSourceId()));
            }
            return;
        }
        if (frame.getSequenceNumber() <= source.sequence) return;
        if (!voiceScope.allows(source.scope, source.player)) return;
        byte[] opus = decrypt(frame.getData());
        if (opus.length < 1 || opus.length > 4096) return;
        source.sequence = frame.getSequenceNumber();
        if (!closed && !deafened && voiceScope.allows(source.scope, source.player))
            audio.accept(new AudioFrame(source.player, source.id, source.sequence, frame.getDistance(), opus, source.scope));
    }

    private void tick() {
        if (socket == null || closed) return;
        long now = System.nanoTime();
        if (now - lastReceived > 30 * SECOND) {
            resetTransport();
            log.accept("Live voice UDP timed out; waiting for server negotiation");
            return;
        }
        if (now >= nextPing) {
            nextPing = now + SECOND;
            try { sendUdp(new PingPacket()); }
            catch (IOException error) { dropped.incrementAndGet(); }
        }
    }

    private byte[] encrypt(byte[] opus) throws GeneralSecurityException {
        byte[] iv = new byte[16]; random.nextBytes(iv);
        var cipher = Cipher.getInstance(AUDIO_CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, audioKey, new IvParameterSpec(iv));
        byte[] data = cipher.doFinal(opus);
        byte[] result = Arrays.copyOf(iv, iv.length + data.length);
        System.arraycopy(data, 0, result, iv.length, data.length);
        return result;
    }

    private byte[] decrypt(byte[] frame) throws GeneralSecurityException {
        if (frame.length < 32 || (frame.length & 15) != 0)
            throw new GeneralSecurityException("Invalid live voice frame size");
        var cipher = Cipher.getInstance(AUDIO_CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, audioKey, new IvParameterSpec(frame, 0, 16));
        return cipher.doFinal(frame, 16, frame.length - 16);
    }

    private void sendTcp(Packet<?> packet) {
        if (closed) return;
        byte[] payload = PacketTcpCodec.encode(packet);
        if (payload != null) tcp.accept(payload);
    }

    private void sendUdp(Packet<?> packet) throws IOException {
        DatagramSocket active = socket;
        if (closed || active == null || secret == null) return;
        byte[] data = PlasmoUdpCodec.encodeThrowing(packet, secret);
        if (data.length > mtu) { dropped.incrementAndGet(); return; }
        active.send(new DatagramPacket(data, data.length));
    }

    private void finishTransmission() {
        if (!transmitting) return;
        transmitting = false;
        if (ready && !closed) sendTcp(new PlayerAudioEndPacket(++sequence, lastActivation, distance));
    }

    private void notifyEnd(Source source, long lastSequence) {
        if (!closed) {
            try { end.accept(new StreamEnd(source.player, source.id, lastSequence, source.scope)); }
            catch (RuntimeException error) { dropped.incrementAndGet(); }
        }
    }

    private void forgetSource(UUID id) {
        Source removed = sources.remove(id);
        requests.remove(id);
        if (removed != null) notifyEnd(removed, removed.sequence);
    }

    private void resetTransport() {
        serverMuted = false;
        proximityAvailable = true; proximityPermitted = true;
        ready = false; configured = false; udpConfirmed = false; transmitting = false;
        DatagramSocket old = socket; socket = null;
        if (old != null) old.close();
        for (Source source : sources.values()) notifyEnd(source, source.sequence);
        sources.clear(); requests.clear();
        audioKey = null; secret = null; sequence = 0; mtu = PlasmoPackets.MTU_SIZE;
        lastActivation = PlasmoPackets.proximityActivationId();
    }

    @Override public void close() {
        closed = true; ready = false;
        DatagramSocket active = socket;
        if (active != null) active.close();
        worker.interrupt();
    }

    private static final class Source {
        final UUID player, id;
        final UUID scope;
        long sequence = -1;
        Source(UUID player, UUID id) { this(player, id, null); }
        Source(UUID player, UUID id, UUID scope) { this.player = player; this.id = id; this.scope = scope; }
    }
}
