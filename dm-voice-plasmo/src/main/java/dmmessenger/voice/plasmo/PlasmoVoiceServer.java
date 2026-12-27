package dmmessenger.voice.plasmo;

import com.google.common.io.ByteStreams;
import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceFrame;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import su.plo.voice.proto.data.encryption.EncryptionInfo;
import su.plo.voice.proto.data.player.VoicePlayerInfo;
import su.plo.voice.proto.packets.Packet;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.tcp.PacketTcpCodec;
import su.plo.voice.proto.packets.tcp.clientbound.*;
import su.plo.voice.proto.packets.tcp.serverbound.*;
import su.plo.voice.proto.packets.udp.PacketUdpCodec;
import su.plo.voice.proto.packets.udp.bothbound.PingPacket;
import su.plo.voice.proto.packets.udp.clientbound.SourceAudioPacket;
import su.plo.voice.proto.packets.udp.serverbound.PlayerAudioPacket;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** One bounded worker owns all transport state; no game APIs or audio persistence. */
public final class PlasmoVoiceServer implements AutoCloseable {
    public record Player(LiveVoiceSession session, String name) { }
    public record Outbound(UUID playerId, UUID sessionId, byte[] payload) { }
    private final LiveVoiceOptions options;
    private final UUID serverId;
    private final Consumer<Outbound> tcp;
    private final Consumer<String> log;
    private final PlasmoEncryption encryption;
    private final DatagramSocket socket;
    private final Thread worker;
    private final LiveVoiceHub hub;
    private final ArrayBlockingQueue<Runnable> commands = new ArrayBlockingQueue<>(256);
    private final AtomicReference<Map<UUID, Player>> players = new AtomicReference<>(Map.of());
    private final AtomicReference<Map<UUID, UUID>> readySources = new AtomicReference<>(Map.of());
    private final Map<UUID, Connection> connections = new HashMap<>();
    private final Map<UUID, Connection> secrets = new HashMap<>();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicInteger connected = new AtomicInteger();
    private Map<UUID, Player> lastPlayers = Map.of();
    private volatile boolean closed;
    private long nextMaintenance;

    public PlasmoVoiceServer(LiveVoiceOptions options, UUID serverId, Consumer<Outbound> tcp,
                            Consumer<String> log) throws IOException, GeneralSecurityException {
        this(options, serverId, tcp, log, new LiveVoiceHub(options.maxDistance()));
    }

    public PlasmoVoiceServer(LiveVoiceOptions options, UUID serverId, Consumer<Outbound> tcp,
                            Consumer<String> log, LiveVoiceHub hub) throws IOException, GeneralSecurityException {
        this.options = Objects.requireNonNull(options);
        this.serverId = Objects.requireNonNull(serverId);
        this.tcp = Objects.requireNonNull(tcp);
        this.log = Objects.requireNonNull(log);
        encryption = new PlasmoEncryption();
        this.hub = Objects.requireNonNull(hub);
        socket = new DatagramSocket(null);
        try {
            socket.bind(new InetSocketAddress(options.bindHost(), options.port()));
            socket.setSoTimeout(10);
        } catch (IOException | RuntimeException error) { socket.close(); throw error; }
        worker = new Thread(this::run, "dmmessenger-live-voice");
        worker.setDaemon(true);
        worker.start();
    }

    /** Publish from the platform thread. Missing/replaced sessions immediately invalidate queued input. */
    public void publishPlayers(Collection<Player> values) {
        Map<UUID, Player> next = new HashMap<>();
        for (var player : values) next.put(player.session().playerId(), player);
        hub.publishPlayers(next.values().stream().map(Player::session).toList());
        players.set(Map.copyOf(next));
    }

    public boolean requestPlayerInfo(UUID playerId, UUID sessionId) {
        return submit(() -> {
            Player player = current(playerId, sessionId);
            if (player == null) return;
            Connection connection = connections.get(playerId);
            if (connection != null && !connection.sessionId.equals(sessionId)) { remove(connection); connection = null; }
            if (connection != null && connection.ready) return;
            long now = System.nanoTime();
            if (connection != null && now - connection.lastRequest < 2_000_000_000L) return;
            if (connection == null) {
                connection = new Connection(player);
                connections.put(playerId, connection);
            }
            connection.lastRequest = now;
            sendTcp(connection, new PlayerInfoRequestPacket());
        });
    }

    public boolean receiveTcp(UUID playerId, UUID sessionId, byte[] payload) {
        if (payload.length < 1 || payload.length > 4096) { dropped.incrementAndGet(); return false; }
        byte[] copy = payload.clone();
        return submit(() -> processTcp(playerId, sessionId, copy));
    }

    public long droppedPackets() { return dropped.get(); }
    public int connectedPlayers() { return connected.get(); }
    public boolean connectedSession(UUID playerId, UUID sessionId) {
        if (closed || current(playerId, sessionId) == null) return false;
        UUID sourceId = readySources.get().get(playerId);
        var source = hub.sourceForPlayer(playerId);
        return sourceId != null && source != null && sourceId.equals(source.sourceId())
                && source.session().sessionId().equals(sessionId);
    }

    public void forgetPlayer(UUID playerId, UUID sessionId) {
        players.updateAndGet(current -> {
            var player = current.get(playerId);
            if (player == null || !player.session().sessionId().equals(sessionId)) return current;
            var next = new HashMap<>(current);
            next.remove(playerId);
            return Map.copyOf(next);
        });
        hub.publishPlayers(players.get().values().stream().map(Player::session).toList());
        submit(() -> {
            Connection connection = connections.get(playerId);
            if (connection != null && connection.sessionId.equals(sessionId)) remove(connection);
        });
    }

    private boolean submit(Runnable command) {
        if (closed || !commands.offer(command)) { dropped.incrementAndGet(); return false; }
        return true;
    }

    private Player current(UUID id, UUID sessionId) {
        Player player = players.get().get(id);
        return player != null && player.session().sessionId().equals(sessionId) ? player : null;
    }

    private void run() {
        byte[] buffer = new byte[options.mtu() + 1];
        try {
            while (!closed) {
                refreshPlayers();
                for (int i = 0; i < 32; i++) {
                    Runnable command = commands.poll();
                    if (command == null) break;
                    try { command.run(); }
                    catch (RuntimeException error) { dropped.incrementAndGet(); }
                }
                maintain();
                var datagram = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(datagram);
                    refreshPlayers();
                    if (datagram.getLength() > options.mtu()) { dropped.incrementAndGet(); continue; }
                    processUdp(datagram);
                } catch (SocketTimeoutException ignored) {
                } catch (IOException | IllegalArgumentException | IllegalStateException error) {
                    if (!closed) dropped.incrementAndGet();
                }
            }
        } catch (RuntimeException error) {
            log.accept("Live voice stopped after an internal error: " + error.getClass().getSimpleName());
        } finally {
            closed = true;
            socket.close();
            for (Connection connection : connections.values()) hub.disconnect(connection, connection.playerId, connection.sessionId);
            commands.clear(); connections.clear(); secrets.clear(); readySources.set(Map.of()); connected.set(0);
        }
    }

    private void refreshPlayers() {
        Map<UUID, Player> latest = players.get();
        if (latest == lastPlayers) return;
        Map<UUID, Player> previous = lastPlayers;
        lastPlayers = latest;
        for (var connection : List.copyOf(connections.values())) {
            Player current = current(connection.playerId, connection.sessionId);
            if (current == null) { remove(connection); continue; }
            Player old = previous.get(connection.playerId);
            if (connection.ready && old != null && (old.session().muted() != current.session().muted()
                    || old.session().canSend() != current.session().canSend())) {
                broadcast(new PlayerInfoUpdatePacket(info(connection)));
            }
        }
        for (Connection connection : connections.values()) {
            var policy = policy(connection);
            if (connection.ready && policy != null) hub.update(connection, policy);
        }
    }

    private LiveVoiceSession policy(Connection connection) {
        Player player = current(connection.playerId, connection.sessionId);
        if (player == null) return null;
        var value = player.session();
        return new LiveVoiceSession(value.playerId(), value.sessionId(), value.world(), value.x(), value.y(), value.z(),
                value.canSend(), value.canReceive(), value.muted() || connection.microphoneDisabled,
                value.deafened() || connection.voiceDisabled);
    }

    private void processTcp(UUID id, UUID sessionId, byte[] payload) {
        Player player = current(id, sessionId);
        if (player == null) return;
        Connection connection = connections.get(id);
        if (connection != null && !connection.sessionId.equals(sessionId)) { remove(connection); connection = null; }
        if (connection == null) {
            connection = new Connection(player);
            connections.put(id, connection);
        }
        if (!connection.allow(options.maxPacketsPerSecond())) { dropped.incrementAndGet(); return; }
        try {
            var decoded = PacketTcpCodec.decode(ByteStreams.newDataInput(payload), PacketDirection.SERVER);
            if (decoded.isEmpty()) return;
            Packet<?> packet = decoded.get();
            if (packet instanceof PlayerInfoPacket info) {
                if (!PlasmoPackets.MINECRAFT_VERSION.equals(info.getMinecraftVersion())
                        || !PlasmoPackets.CLIENT_VERSION.equals(info.getVersion())) {
                    log.accept("Live voice client version not supported for " + player.name());
                    return;
                }
                // A fresh exchange replaces the old token/source, including reconnects without a game reconnect.
                reset(connection);
                connection.encryption = encryption.forPlayer(info.getPublicKey());
                connection.microphoneDisabled = info.isMicrophoneMuted();
                connection.voiceDisabled = info.isVoiceDisabled();
                connection.secret = UUID.randomUUID();
                connection.sourceId = UUID.randomUUID();
                secrets.put(connection.secret, connection);
                sendTcp(connection, new ConnectionPacket(connection.secret,
                        options.publicHost().isEmpty() ? "0.0.0.0" : options.publicHost(), options.advertisedPort()));
            } else if (packet instanceof PlayerStatePacket state) {
                connection.microphoneDisabled = state.isMicrophoneMuted();
                connection.voiceDisabled = state.isVoiceDisabled();
                var policy = policy(connection);
                if (policy != null) hub.update(connection, policy);
                if (connection.ready) broadcast(new PlayerInfoUpdatePacket(info(connection)));
            } else if (connection.ready && packet instanceof SourceInfoRequestPacket request) {
                var scoped = connection.scopedSources.get(request.getSourceId());
                if (scoped != null) {
                    var source = hub.audibleSource(connection, scoped.originalSource());
                    if (source != null && scoped.scope().equals(hub.audioScope(scoped.conversation())))
                        sendTcp(connection, PlasmoPackets.playerSource(request.getSourceId(), info(source), scoped.scope()));
                } else {
                    var source = hub.audibleSource(connection, request.getSourceId());
                    if (source != null && hub.audioScopeForPlayer(source.session().playerId(), source.session().sessionId()) == null)
                        sendTcp(connection, PlasmoPackets.playerSource(source.sourceId(), info(source)));
                }
            } else if (connection.ready && packet instanceof PlayerAudioEndPacket end) {
                if (!activation(connection).equals(end.getActivationId())
                        || end.getDistance() < 1 || end.getDistance() > options.maxDistance()
                        || end.getSequenceNumber() <= connection.lastSequence) return;
                connection.lastSequence = end.getSequenceNumber();
                hub.send(connection, LiveVoiceFrame.end(id, sessionId, end.getSequenceNumber(), end.getDistance()));
            } else if (packet instanceof LanguageRequestPacket language) {
                sendTcp(connection, new LanguagePacket(language.getLanguage(), Map.of("pv.activation.proximity",
                        language.getLanguage().startsWith("ru") ? "Близкий голос" : "Proximity")));
            }
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | IllegalStateException error) {
            dropped.incrementAndGet();
        }
    }

    private void processUdp(DatagramPacket datagram) throws IOException {
        var input = ByteStreams.newDataInput(Arrays.copyOf(datagram.getData(), datagram.getLength()));
        var packet = PacketUdpCodec.decodeThrowing(input, PacketDirection.SERVER);
        Connection connection = secrets.get(packet.getSecret());
        if (connection == null || current(connection.playerId, connection.sessionId) == null) return;
        if (!connection.allow(options.maxPacketsPerSecond())) { dropped.incrementAndGet(); return; }
        var address = (InetSocketAddress) datagram.getSocketAddress();
        if (connection.address != null && !connection.address.equals(address)) return;
        var value = packet.getPacketUntyped();
        if (!connection.ready) {
            if (!(value instanceof PingPacket) || connection.encryption == null) return;
            connection.address = address;
            connection.ready = true;
            connection.lastReceived = System.nanoTime();
            Connection recipient = connection;
            Player player = current(connection.playerId, connection.sessionId);
            hub.register(connection, policy(connection), player.name(), connection.sourceId,
                    delivery -> submit(() -> deliver(recipient, delivery)));
            readySources.updateAndGet(previous -> {
                var next = new HashMap<>(previous); next.put(recipient.playerId, recipient.sourceId); return Map.copyOf(next);
            });
            connected.incrementAndGet();
            sendTcp(connection, PlasmoPackets.proximityConfig(serverId, connection.encryption,
                    options.maxDistance(), options.mtu(), Map.of("pv.activation.proximity", true)));
            sendTcp(connection, new PlayerListPacket(hub.sources().stream().map(this::info).toList()));
            broadcast(new PlayerInfoUpdatePacket(info(connection)));
            sendUdp(connection, new PingPacket());
            log.accept("Live voice connected: " + connection.playerId);
            return;
        }
        connection.lastReceived = System.nanoTime();
        if (value instanceof PingPacket) return;
        if (!(value instanceof PlayerAudioPacket audio) || audio.isStereo()
                || !activation(connection).equals(audio.getActivationId())
                || audio.getSequenceNumber() <= connection.lastSequence
                || audio.getDistance() < 1 || audio.getDistance() > options.maxDistance()) return;
        try {
            byte[] opus = encryption.decrypt(audio.getData());
            var frame = new LiveVoiceFrame(connection.playerId, connection.sessionId,
                    audio.getSequenceNumber(), audio.getDistance(), opus);
            connection.lastSequence = audio.getSequenceNumber();
            hub.send(connection, frame);
        } catch (GeneralSecurityException | IllegalArgumentException error) { dropped.incrementAndGet(); }
    }

    private VoicePlayerInfo info(Connection connection) {
        Player player = current(connection.playerId, connection.sessionId);
        var policy = policy(connection);
        return new VoicePlayerInfo(connection.playerId, player == null ? "" : player.name(),
                policy == null || policy.muted() || !policy.canSend(), connection.voiceDisabled, connection.microphoneDisabled);
    }

    private UUID activation(Connection connection) {
        UUID scope = hub.audioScopeForPlayer(connection.playerId, connection.sessionId);
        return scope == null ? PlasmoPackets.proximityActivationId() : scope;
    }

    private VoicePlayerInfo info(LiveVoiceHub.Source source) {
        LiveVoiceSession policy = source.session();
        return new VoicePlayerInfo(policy.playerId(), source.name(), !policy.transmittingAllowed(),
                !policy.receivingAllowed(), policy.muted());
    }

    private void deliver(Connection target, LiveVoiceHub.Delivery delivery) {
        if (!target.ready || !hub.canDeliver(target, delivery)) return;
        var source = hub.source(delivery.source().sourceId());
        if (source == null || !hub.canDeliver(target, delivery)) return;
        LiveVoiceFrame frame = delivery.frame();
        UUID scope = delivery.route().conversationId() == null ? null : hub.audioScope(delivery.route().conversationId());
        if (delivery.route().conversationId() != null && scope == null) return;
        UUID sourceId = scope == null ? source.sourceId() : UUID.nameUUIDFromBytes(
                ("dm-call-source:" + scope + ":" + source.sourceId()).getBytes(StandardCharsets.UTF_8));
        if (scope != null) {
            target.scopedSources.put(sourceId, new ScopedSource(source.sourceId(), scope, delivery.route().conversationId()));
            if (target.scopedSources.size() > 128) target.scopedSources.remove(target.scopedSources.keySet().iterator().next());
        }
        if (frame.kind() == LiveVoiceFrame.Kind.END) {
            sendTcp(target, new SourceAudioEndPacket(sourceId, frame.sequence()));
            return;
        }
        try {
            if (target.announcedSources.add(sourceId)) {
                sendTcp(target, new PlayerInfoUpdatePacket(info(source)));
                sendTcp(target, PlasmoPackets.playerSource(sourceId, info(source), scope == null ? PlasmoPackets.proximityLineId() : scope));
                if (target.announcedSources.size() > 128) {
                    var oldest = target.announcedSources.iterator();
                    oldest.next(); oldest.remove();
                }
            }
            byte[] encrypted = encryption.encrypt(frame.opus());
            if (hub.canDeliver(target, delivery)) sendUdp(target, new SourceAudioPacket(frame.sequence(), (byte) 0,
                    encrypted, sourceId, (short) Math.ceil(frame.distance())));
        } catch (GeneralSecurityException error) { dropped.incrementAndGet(); }
    }

    private void broadcast(Packet<?> packet) {
        for (Connection connection : connections.values()) if (connection.ready) sendTcp(connection, packet);
    }

    private void sendTcp(Connection connection, Packet<?> packet) {
        if (current(connection.playerId, connection.sessionId) == null) return;
        byte[] payload = PacketTcpCodec.encode(packet);
        if (payload != null) tcp.accept(new Outbound(connection.playerId, connection.sessionId, payload));
    }

    private void sendUdp(Connection connection, Packet<?> packet) {
        if (!connection.ready || connection.address == null || current(connection.playerId, connection.sessionId) == null) return;
        try {
            byte[] data = PacketUdpCodec.encodeThrowing(packet, connection.secret);
            if (data.length <= options.mtu()) socket.send(new DatagramPacket(data, data.length, connection.address));
            else dropped.incrementAndGet();
        } catch (IOException error) { if (!closed) dropped.incrementAndGet(); }
    }

    private void maintain() {
        long now = System.nanoTime();
        if (now < nextMaintenance) return;
        nextMaintenance = now + 1_000_000_000L;
        for (var connection : List.copyOf(connections.values())) {
            if (!connection.ready) continue;
            if (now - connection.lastReceived > options.sessionTimeoutSeconds() * 1_000_000_000L) {
                reset(connection);
                sendTcp(connection, new PlayerInfoRequestPacket());
            } else sendUdp(connection, new PingPacket());
        }
    }

    private void reset(Connection connection) {
        readySources.updateAndGet(previous -> {
            if (!Objects.equals(previous.get(connection.playerId), connection.sourceId)) return previous;
            var next = new HashMap<>(previous); next.remove(connection.playerId); return Map.copyOf(next);
        });
        if (connection.secret != null) secrets.remove(connection.secret);
        if (connection.ready) {
            connected.decrementAndGet();
            connection.ready = false;
            hub.disconnect(connection, connection.playerId, connection.sessionId);
            broadcast(new PlayerDisconnectPacket(connection.playerId));
        }
        connection.address = null;
        connection.encryption = null;
        connection.secret = null;
        connection.lastSequence = -1;
        connection.announcedSources.clear();
        connection.scopedSources.clear();
    }

    private void remove(Connection connection) {
        reset(connection);
        connections.remove(connection.playerId, connection);
    }

    @Override public void close() {
        closed = true;
        socket.close();
        if (Thread.currentThread() != worker) {
            try { worker.join(1500); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        players.set(Map.of());
    }

    private static final class Connection {
        final UUID playerId;
        final UUID sessionId;
        final Set<UUID> announcedSources = new LinkedHashSet<>();
        final Map<UUID, ScopedSource> scopedSources = new LinkedHashMap<>();
        UUID secret, sourceId;
        InetSocketAddress address;
        EncryptionInfo encryption;
        boolean ready, microphoneDisabled, voiceDisabled;
        long lastSequence = -1, lastReceived, lastRequest, window;
        int packets;
        Connection(Player player) { playerId = player.session().playerId(); sessionId = player.session().sessionId(); }
        boolean allow(int limit) {
            long now = System.nanoTime();
            if (now - window >= 1_000_000_000L) { window = now; packets = 0; }
            return ++packets <= limit;
        }
    }
    private record ScopedSource(UUID originalSource, UUID scope, UUID conversation) { }
}
