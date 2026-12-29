package dmmessenger.voice.simple;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** Device-independent client for the Simple Voice Chat compatibility-20 control and audio protocol. */
public final class SimpleVoiceClient implements AutoCloseable {
    public static final List<String> INCOMING = List.of(SimpleVoicePackets.SECRET, SimpleVoicePackets.STATE,
            SimpleVoicePackets.STATES, SimpleVoicePackets.REMOVE_STATE, SimpleVoicePackets.ADD_GROUP,
            SimpleVoicePackets.REMOVE_GROUP, SimpleVoicePackets.JOINED_GROUP);
    public record Outbound(String channel, byte[] payload) {
        public Outbound { Objects.requireNonNull(channel); payload = payload.clone(); }
        @Override public byte[] payload() { return payload.clone(); }
    }
    public record AudioFrame(UUID sourcePlayerId, UUID sourceSessionId, long sequence, short distance,
                             byte[] opus, boolean groupAudio) {
        public AudioFrame(UUID player, UUID source, long sequence, short distance, byte[] opus) {
            this(player, source, sequence, distance, opus, false);
        }
        public AudioFrame { opus = opus.clone(); }
        @Override public byte[] opus() { return opus.clone(); }
    }
    public record StreamEnd(UUID sourcePlayerId, UUID sourceSessionId, long sequence) { }
    private record Source(UUID player, UUID localSource, long sequence) { }
    record Address(String host, int port) { }
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final int MAX_SOURCES = 256;
    private final Consumer<Outbound> tcp;
    private final Consumer<AudioFrame> audio;
    private final Consumer<StreamEnd> end;
    private final Consumer<String> log;
    private final ArrayBlockingQueue<Runnable> commands = new ArrayBlockingQueue<>(256);
    private final Map<UUID, Source> sources = new LinkedHashMap<>(16, .75F, true);
    private final AtomicLong dropped = new AtomicLong();
    private final Thread worker;
    private volatile DatagramSocket socket;
    private volatile boolean closed, ready, microphoneDisabled, deafened;
    private volatile UUID localPlayer, joinedGroup;
    private UUID secret, serverPlayer;
    private volatile UUID generation = UUID.randomUUID();
    private boolean authenticated, transmitting;
    private int mtu = 1024, keepAliveMillis = 1000;
    private short distance = 32;
    private long sequence, lastReceived, nextRetry, initializedAt, nextRequest;

    /** All callbacks run on one bounded transport worker; adapters schedule their game-thread sends. */
    public SimpleVoiceClient(Consumer<Outbound> tcp, Consumer<AudioFrame> audio,
                             Consumer<StreamEnd> end, Consumer<String> log) {
        this.tcp = Objects.requireNonNull(tcp); this.audio = Objects.requireNonNull(audio);
        this.end = Objects.requireNonNull(end); this.log = Objects.requireNonNull(log);
        worker = new Thread(this::run, "dm-simple-voice-client"); worker.setDaemon(true); worker.start();
    }
    public boolean ready() { return ready && !closed; }
    public boolean serverMuted() { return false; } // SVC has no server mute permission field in this protocol.
    public long droppedPackets() { return dropped.get(); }
    public UUID joinedGroup() { return joinedGroup; }
    public void setLocalPlayer(UUID id) {
        localPlayer = id;
        submit(() -> { if (serverPlayer != null && id != null && !id.equals(serverPlayer)) resetTransport(); });
    }
    public void requestSecret() {
        submit(() -> {
            long now = System.nanoTime();
            if (ready || socket != null || now < nextRequest) return;
            nextRequest = now + SECOND;
            tcp.accept(new Outbound(SimpleVoicePackets.REQUEST_SECRET,
                    SimpleVoicePackets.encode(out -> out.writeInt(SimpleVoicePackets.COMPATIBILITY))));
        });
    }
    public boolean acceptTcp(String channel, byte[] payload, String minecraftRemoteHost) {
        if (!INCOMING.contains(channel) || payload == null || payload.length > 65_536
                || minecraftRemoteHost == null || minecraftRemoteHost.isBlank() || minecraftRemoteHost.length() > 253) {
            dropped.incrementAndGet(); return false;
        }
        byte[] copy = payload.clone();
        return submit(() -> processTcp(channel, copy, minecraftRemoteHost));
    }
    public void setState(boolean microphoneDisabled, boolean deafened) {
        this.microphoneDisabled = microphoneDisabled; this.deafened = deafened;
        submit(() -> {
            if (microphoneDisabled || deafened) finishTransmission();
            if (secret != null) sendState();
        });
    }
    public boolean sendAudio(byte[] opus) {
        if (!ready() || microphoneDisabled || deafened || opus == null || !SimpleVoiceServer.compatibleOpus(opus)) return false;
        byte[] copy = opus.clone(); UUID capturedGeneration = generation;
        return submit(() -> {
            if (!ready || microphoneDisabled || deafened || !capturedGeneration.equals(generation)) return;
            sendMic(copy); transmitting = true;
        });
    }
    public void endAudio() { submit(this::finishTransmission); }
    private boolean submit(Runnable command) {
        if (closed || !commands.offer(command)) { dropped.incrementAndGet(); return false; }
        return true;
    }
    private void run() {
        byte[] buffer = new byte[65_508];
        try {
            while (!closed) {
                if (socket == null) {
                    Runnable command = commands.poll(10, TimeUnit.MILLISECONDS);
                    if (command != null) execute(command);
                }
                for (int i = 0; i < 32; i++) {
                    Runnable command = commands.poll(); if (command == null || closed) break; execute(command);
                }
                tick();
                DatagramSocket active = socket;
                if (active == null || closed) continue;
                var packet = new DatagramPacket(buffer, Math.min(buffer.length, mtu + 1));
                try {
                    active.receive(packet);
                    if (packet.getLength() > mtu) { dropped.incrementAndGet(); continue; }
                    processUdp(Arrays.copyOf(packet.getData(), packet.getLength()));
                } catch (SocketTimeoutException ignored) {
                } catch (IOException | GeneralSecurityException | RuntimeException error) { if (!closed) dropped.incrementAndGet(); }
            }
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        finally { resetTransport(); commands.clear(); }
    }
    private void execute(Runnable command) {
        try { command.run(); }
        catch (RuntimeException error) { dropped.incrementAndGet(); }
    }
    private void processTcp(String channel, byte[] payload, String remoteHost) {
        try {
            var input = SimpleVoicePackets.input(payload);
            switch (channel) {
                case SimpleVoicePackets.SECRET -> {
                    UUID nextSecret = SimpleVoicePackets.uuid(input); int port = input.readInt();
                    UUID player = SimpleVoicePackets.uuid(input); int codec = input.readUnsignedByte();
                    int nextMtu = input.readInt(); double radius = input.readDouble(); int heartbeat = input.readInt();
                    SimpleVoicePackets.bool(input); String host = SimpleVoicePackets.text(input, 253);
                    SimpleVoicePackets.bool(input); SimpleVoicePackets.complete(input);
                    if (localPlayer != null && !localPlayer.equals(player)) throw new IOException("Voice identity mismatch");
                    if (codec > 2 || nextMtu < 512 || nextMtu > 65_507 || !Double.isFinite(radius)
                            || radius < 1 || radius > Short.MAX_VALUE || heartbeat < 100 || heartbeat > 60_000)
                        throw new IOException("Unsupported voice transport parameters");
                    Address endpoint = address(host, remoteHost, port);
                    resetTransport();
                    var opened = new DatagramSocket();
                    try {
                        opened.connect(new InetSocketAddress(endpoint.host(), endpoint.port())); opened.setSoTimeout(10);
                    } catch (Exception error) { opened.close(); throw error; }
                    secret = nextSecret; serverPlayer = player; mtu = nextMtu; distance = (short) Math.ceil(radius);
                    keepAliveMillis = heartbeat; generation = UUID.randomUUID(); initializedAt = System.nanoTime();
                    lastReceived = initializedAt; nextRetry = 0; socket = opened;
                    sendState();
                }
                case SimpleVoicePackets.STATE -> { readState(input); SimpleVoicePackets.complete(input); }
                case SimpleVoicePackets.STATES -> {
                    int count = input.readInt(); if (count < 0 || count > 1024) throw new IOException("Voice state count");
                    for (int i = 0; i < count; i++) readState(input); SimpleVoicePackets.complete(input);
                }
                case SimpleVoicePackets.REMOVE_STATE -> {
                    UUID player = SimpleVoicePackets.uuid(input); SimpleVoicePackets.complete(input);
                    sources.values().removeIf(source -> source.player().equals(player));
                }
                case SimpleVoicePackets.JOINED_GROUP -> {
                    UUID next = SimpleVoicePackets.bool(input) ? SimpleVoicePackets.uuid(input) : null;
                    boolean denied = SimpleVoicePackets.bool(input); SimpleVoicePackets.complete(input);
                    if (!denied) { joinedGroup = next; sources.clear(); }
                }
                case SimpleVoicePackets.ADD_GROUP -> {
                    SimpleVoicePackets.uuid(input); SimpleVoicePackets.text(input, 512);
                    SimpleVoicePackets.bool(input); SimpleVoicePackets.bool(input); SimpleVoicePackets.bool(input);
                    int mode = input.readShort(); if (mode < 0 || mode > 2) throw new IOException("Group type");
                    SimpleVoicePackets.complete(input);
                }
                case SimpleVoicePackets.REMOVE_GROUP -> {
                    UUID id = SimpleVoicePackets.uuid(input); SimpleVoicePackets.complete(input);
                    if (id.equals(joinedGroup)) joinedGroup = null;
                }
                default -> throw new IOException("Unexpected voice control channel");
            }
        } catch (Exception error) { dropped.incrementAndGet(); }
    }
    private void readState(DataInputStream input) throws IOException {
        SimpleVoicePackets.bool(input); SimpleVoicePackets.bool(input);
        UUID player = SimpleVoicePackets.uuid(input); SimpleVoicePackets.text(input, 512);
        UUID group = SimpleVoicePackets.bool(input) ? SimpleVoicePackets.uuid(input) : null;
        if (player.equals(localPlayer)) joinedGroup = group;
    }
    static Address address(String advertised, String fallbackHost, int port) throws IOException {
        if (port < 1 || port > 65_535 || fallbackHost == null || fallbackHost.isBlank() || fallbackHost.length() > 253)
            throw new IOException("Invalid voice endpoint");
        if (advertised.isEmpty()) return new Address(fallbackHost, port);
        if (advertised.chars().allMatch(Character::isDigit)) {
            try { int override = Integer.parseInt(advertised); if (override < 1 || override > 65_535) throw new IOException("Voice port"); return new Address(fallbackHost, override); }
            catch (NumberFormatException invalid) { throw new IOException("Voice port", invalid); }
        }
        try {
            URI uri = new URI("voicechat://" + advertised);
            String host = uri.getHost(); int override = uri.getPort();
            if (host == null || host.isBlank() || host.length() > 253 || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawPath() != null && !uri.getRawPath().isEmpty() || override == 0 || override > 65_535)
                throw new IOException("Invalid voice host");
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            return new Address(host, override < 0 ? port : override);
        } catch (java.net.URISyntaxException invalid) { throw new IOException("Invalid voice host", invalid); }
    }
    private void tick() {
        if (socket == null || secret == null) return;
        long now = System.nanoTime();
        long timeout = ready ? TimeUnit.MILLISECONDS.toNanos(keepAliveMillis * 10L) : 30 * SECOND;
        if (now - (ready ? lastReceived : initializedAt) > timeout) {
            resetTransport(); nextRequest = now + SECOND; log.accept("Simple Voice Chat connection timed out"); return;
        }
        if (!ready && now >= nextRetry) {
            nextRetry = now + SECOND;
            if (!authenticated) sendUdp(SimpleVoicePackets.encode(out -> {
                out.writeByte(SimpleVoicePackets.AUTHENTICATE); SimpleVoicePackets.uuid(out, serverPlayer); SimpleVoicePackets.uuid(out, secret);
            }));
            else sendUdp(SimpleVoicePackets.signal(SimpleVoicePackets.CHECK));
        }
    }
    private void processUdp(byte[] datagram) throws IOException, GeneralSecurityException {
        if (secret == null) return;
        var envelope = SimpleVoicePackets.input(datagram);
        if (envelope.readUnsignedByte() != 255) throw new IOException("Voice marker");
        byte[] encrypted = SimpleVoicePackets.bytes(envelope, mtu); SimpleVoicePackets.complete(envelope);
        var input = SimpleVoicePackets.input(SimpleVoicePackets.decrypt(secret, encrypted));
        int type = input.readUnsignedByte();
        if (type == SimpleVoicePackets.AUTHENTICATED) {
            SimpleVoicePackets.complete(input); authenticated = true; nextRetry = 0;
        } else if (type == SimpleVoicePackets.CHECKED) {
            SimpleVoicePackets.complete(input); if (!authenticated) return;
            if (!ready) log.accept("Simple Voice Chat connected"); ready = true;
        } else if (type == SimpleVoicePackets.KEEP_ALIVE) {
            SimpleVoicePackets.complete(input); if (!authenticated) return; sendUdp(SimpleVoicePackets.signal(type));
        } else if (type == SimpleVoicePackets.PING) {
            UUID id = SimpleVoicePackets.uuid(input); long value = input.readLong(); SimpleVoicePackets.complete(input);
            if (!authenticated) return;
            sendUdp(SimpleVoicePackets.encode(out -> { out.writeByte(type); SimpleVoicePackets.uuid(out, id); out.writeLong(value); }));
        } else if (type == SimpleVoicePackets.PLAYER_SOUND || type == SimpleVoicePackets.GROUP_SOUND) {
            if (!ready) return;
            UUID channel = SimpleVoicePackets.uuid(input), player = SimpleVoicePackets.uuid(input);
            byte[] opus = SimpleVoicePackets.bytes(input, 1275); long incomingSequence = input.readLong();
            float radius = type == SimpleVoicePackets.PLAYER_SOUND ? input.readFloat() : Short.MAX_VALUE;
            int flags = input.readUnsignedByte();
            if ((flags & ~3) != 0 || type == SimpleVoicePackets.GROUP_SOUND && (flags & 1) != 0)
                throw new IOException("Voice sound flags");
            if ((flags & 2) != 0) SimpleVoicePackets.text(input, 16);
            SimpleVoicePackets.complete(input);
            if (!Float.isFinite(radius) || radius < 1 || radius > Short.MAX_VALUE || incomingSequence < 0
                    || opus.length > 0 && !SimpleVoiceServer.compatibleOpus(opus)) throw new IOException("Unsupported voice sound");
            if (!closed && !player.equals(localPlayer) && !deafened) {
                Source old = sources.get(channel);
                if (old != null && (!old.player().equals(player) || incomingSequence <= old.sequence())) return;
                UUID source = old == null ? UUID.nameUUIDFromBytes(("dm-svc:" + generation + ":" + channel).getBytes(StandardCharsets.UTF_8)) : old.localSource();
                sources.put(channel, new Source(player, source, incomingSequence));
                while (sources.size() > MAX_SOURCES) sources.remove(sources.keySet().iterator().next());
                if (opus.length == 0) end.accept(new StreamEnd(player, source, incomingSequence));
                else audio.accept(new AudioFrame(player, source, incomingSequence, (short) Math.ceil(radius), opus,
                        type == SimpleVoicePackets.GROUP_SOUND));
            }
        } else throw new IOException("Unsupported voice datagram");
        lastReceived = System.nanoTime();
    }
    private void sendState() {
        tcp.accept(new Outbound(SimpleVoicePackets.UPDATE_STATE, new byte[]{(byte) (deafened ? 1 : 0)}));
    }
    private void sendMic(byte[] opus) {
        sendUdp(SimpleVoicePackets.encode(out -> {
            out.writeByte(SimpleVoicePackets.MIC); SimpleVoicePackets.bytes(out, opus); out.writeLong(++sequence); out.writeBoolean(false);
        }));
    }
    private void finishTransmission() {
        if (ready && transmitting) sendMic(new byte[0]);
        transmitting = false;
    }
    private void sendUdp(byte[] plain) {
        DatagramSocket active = socket;
        if (active == null || secret == null || serverPlayer == null || closed) return;
        try {
            byte[] encrypted = SimpleVoicePackets.encrypt(secret, plain);
            byte[] datagram = SimpleVoicePackets.encode(out -> {
                out.writeByte(255); SimpleVoicePackets.uuid(out, serverPlayer); SimpleVoicePackets.bytes(out, encrypted);
            });
            if (datagram.length > mtu) { dropped.incrementAndGet(); return; }
            active.send(new DatagramPacket(datagram, datagram.length));
        } catch (IOException | GeneralSecurityException error) { dropped.incrementAndGet(); }
    }
    private void resetTransport() {
        ready = false; authenticated = false; transmitting = false;
        DatagramSocket old = socket; socket = null; if (old != null) old.close();
        secret = null; serverPlayer = null; sequence = 0; sources.clear(); joinedGroup = null;
        generation = UUID.randomUUID();
    }
    @Override public void close() {
        closed = true; DatagramSocket active = socket; if (active != null) active.close(); worker.interrupt();
    }
}
