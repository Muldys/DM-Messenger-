package dmmessenger.voice.simple;

import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceFrame;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.group.VoiceGroupControl;
import io.github.jaredmdobson.concentus.OpusPacketInfo;
import java.io.IOException;
import java.net.*;
import java.security.GeneralSecurityException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Proximity adapter for unmodified Simple Voice Chat clients; no upstream implementation is bundled. */
public final class SimpleVoiceServer implements AutoCloseable {
    public record Player(LiveVoiceSession session, String name) { }
    public record Outbound(UUID playerId, UUID sessionId, String channel, byte[] payload) { }
    public static final List<String> INCOMING = List.of(SimpleVoicePackets.REQUEST_SECRET, SimpleVoicePackets.UPDATE_STATE,
            SimpleVoicePackets.CREATE_GROUP, SimpleVoicePackets.JOIN_GROUP, SimpleVoicePackets.LEAVE_GROUP);
    public static final List<String> OUTGOING = List.of(SimpleVoicePackets.SECRET, SimpleVoicePackets.STATE,
            SimpleVoicePackets.STATES, SimpleVoicePackets.REMOVE_STATE, SimpleVoicePackets.ADD_GROUP,
            SimpleVoicePackets.REMOVE_GROUP, SimpleVoicePackets.JOINED_GROUP);
    private final LiveVoiceOptions options;
    private final LiveVoiceHub hub;
    private final Consumer<Outbound> tcp;
    private final Consumer<String> log;
    private final DatagramSocket socket;
    private final Thread worker;
    private final ArrayBlockingQueue<Runnable> commands = new ArrayBlockingQueue<>(256);
    private final AtomicReference<Map<UUID, Player>> players = new AtomicReference<>(Map.of());
    private final Map<UUID, Connection> connections = new HashMap<>();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicInteger connected = new AtomicInteger();
    private final AtomicReference<Map<UUID, UUID>> readySources = new AtomicReference<>(Map.of());
    private volatile Consumer<VoiceGroupControl.Request> groupRequests;
    private Map<UUID, Player> lastPlayers = Map.of();
    private volatile boolean closed;
    private long nextMaintenance, nextGroupSync;
    private int groupSyncCursor;

    public SimpleVoiceServer(LiveVoiceOptions options, LiveVoiceHub hub, Consumer<Outbound> tcp,
                             Consumer<String> log) throws IOException {
        this.options = Objects.requireNonNull(options); this.hub = Objects.requireNonNull(hub);
        this.tcp = Objects.requireNonNull(tcp); this.log = Objects.requireNonNull(log);
        socket = new DatagramSocket(null);
        try { socket.bind(new InetSocketAddress(options.bindHost(), options.port())); socket.setSoTimeout(10); }
        catch (IOException | RuntimeException error) { socket.close(); throw error; }
        worker = new Thread(this::run, "dm-simple-voice"); worker.setDaemon(true); worker.start();
    }
    public void publishPlayers(Collection<Player> values) {
        Map<UUID, Player> next = new HashMap<>();
        for (var player : values) next.put(player.session().playerId(), player);
        hub.publishPlayers(next.values().stream().map(Player::session).toList());
        players.set(Map.copyOf(next));
    }
    public boolean receiveTcp(UUID player, UUID session, String channel, byte[] payload) {
        int limit = channel.equals(SimpleVoicePackets.CREATE_GROUP) || channel.equals(SimpleVoicePackets.JOIN_GROUP) ? 2_048 : 32;
        if (!INCOMING.contains(channel) || payload.length > limit) { dropped.incrementAndGet(); return false; }
        byte[] copy = payload.clone();
        return submit(() -> processTcp(player, session, channel, copy));
    }
    public void forgetPlayer(UUID player, UUID session) {
        players.updateAndGet(current -> {
            var old = current.get(player);
            if (old == null || !old.session().sessionId().equals(session)) return current;
            var next = new HashMap<>(current); next.remove(player); return Map.copyOf(next);
        });
        submit(() -> { var connection = connections.get(player);
            if (connection != null && connection.sessionId.equals(session)) remove(connection); });
    }
    public long droppedPackets() { return dropped.get(); }
    public int connectedPlayers() { return connected.get(); }
    public boolean connectedSession(UUID playerId, UUID sessionId) {
        synchronized (hub) {
            var source = hub.sourceForPlayer(playerId);
            return current(playerId, sessionId) != null && source != null
                    && source.session().sessionId().equals(sessionId)
                    && source.sourceId().equals(readySources.get().get(playerId));
        }
    }
    public void setGroupRequests(Consumer<VoiceGroupControl.Request> requests) {
        boolean enable = groupRequests == null;
        groupRequests = Objects.requireNonNull(requests);
        if (enable) submit(() -> {
            for (var connection : connections.values()) {
                renewTransport(connection);
                if (connection.ready) requestGroups(connection, VoiceGroupControl.Action.LIST, null, "", "");
            }
        });
    }
    public void publishGroups(UUID playerId, UUID sessionId, VoiceGroupControl.Snapshot snapshot) {
        Objects.requireNonNull(snapshot);
        if (snapshot.groups().size() > 512) throw new IllegalArgumentException("Too many voice groups");
        submit(() -> {
            var connection = connections.get(playerId);
            if (connection == null || !connection.sessionId.equals(sessionId) || current(playerId, sessionId) == null) return;
            var previous = connection.groups;
            connection.groups = snapshot;
            boolean changed = !Objects.equals(previous.joinedGroup(), snapshot.joinedGroup())
                    || !Objects.equals(previous.audioScopeId(), snapshot.audioScopeId());
            if (changed) renewTransport(connection);
            syncGroups(connection, false);
            boolean completed = !snapshot.message().isEmpty();
            if (changed || completed && "OK".equals(snapshot.message()))
                queueJoined(connection);
            else if (completed && connection.pendingGroupAction)
                sendTcp(connection, SimpleVoicePackets.JOINED_GROUP, SimpleVoicePackets.joinedGroup(null, true));
            if (completed) connection.pendingGroupAction = false;
            broadcastStates();
        });
    }
    private boolean submit(Runnable command) {
        if (closed || !commands.offer(command)) { dropped.incrementAndGet(); return false; } return true;
    }
    private Player current(UUID player, UUID session) {
        var value = players.get().get(player);
        return value != null && value.session().sessionId().equals(session) ? value : null;
    }
    private LiveVoiceSession policy(Connection connection) {
        var player = current(connection.playerId, connection.sessionId);
        if (player == null) return null;
        var p = player.session();
        return new LiveVoiceSession(p.playerId(), p.sessionId(), p.world(), p.x(), p.y(), p.z(),
                p.canSend(), p.canReceive(), p.muted(), p.deafened() || connection.disabled);
    }
    private void run() {
        byte[] buffer = new byte[options.mtu() + 1];
        try {
            while (!closed) {
                refreshPlayers();
                for (int i = 0; i < 32; i++) {
                    Runnable command = commands.poll(); if (command == null) break;
                    try { command.run(); } catch (RuntimeException error) { dropped.incrementAndGet(); }
                }
                maintain();
                flushGroups();
                var datagram = new DatagramPacket(buffer, buffer.length);
                try { socket.receive(datagram); refreshPlayers(); processUdp(datagram); }
                catch (SocketTimeoutException ignored) { }
                catch (IOException | GeneralSecurityException | RuntimeException error) { if (!closed) dropped.incrementAndGet(); }
            }
        } finally {
            for (var connection : List.copyOf(connections.values())) remove(connection);
            closed = true; socket.close(); commands.clear(); connected.set(0);
        }
    }
    private void refreshPlayers() {
        Map<UUID, Player> latest = players.get();
        if (latest == lastPlayers) return;
        lastPlayers = latest;
        for (var connection : List.copyOf(connections.values())) {
            var policy = policy(connection);
            if (policy == null) remove(connection);
            else if (connection.ready) hub.update(connection, policy);
        }
    }
    private void processTcp(UUID id, UUID session, String channel, byte[] payload) {
        var player = current(id, session); if (player == null) return;
        try {
            var connection = connections.get(id);
            if (channel.equals(SimpleVoicePackets.REQUEST_SECRET)) {
                if (SimpleVoicePackets.compatibility(payload) != SimpleVoicePackets.COMPATIBILITY) return;
                long now = System.nanoTime();
                if (connection != null && now - connection.lastRequest < 1_000_000_000L) return;
                if (connection != null) remove(connection);
                connection = new Connection(player, now); connections.put(id, connection);
                announceSecret(connection);
                sendStates(connection);
            } else if (connection != null && connection.sessionId.equals(session)) {
                if (channel.equals(SimpleVoicePackets.UPDATE_STATE)) {
                    connection.disabled = SimpleVoicePackets.disabled(payload);
                    if (connection.ready) hub.update(connection, policy(connection));
                    broadcastStates();
                } else if (connection.ready && groupRequests != null && connection.allowGroupRequest()) {
                    if (channel.equals(SimpleVoicePackets.CREATE_GROUP)) {
                        var group = SimpleVoicePackets.createGroup(payload);
                        connection.pendingGroupAction = true;
                        groupRequests.accept(new VoiceGroupControl.Request(connection.playerId, connection.sessionId,
                                VoiceGroupControl.Action.CREATE, null, group.name(), group.password(), null, "", group.type()));
                    } else if (channel.equals(SimpleVoicePackets.JOIN_GROUP)) {
                        var group = SimpleVoicePackets.joinGroup(payload);
                        requestGroups(connection, VoiceGroupControl.Action.JOIN, group.id(), "", group.password());
                    } else if (channel.equals(SimpleVoicePackets.LEAVE_GROUP)) {
                        if (payload.length != 0) throw new IOException("Trailing leave-group bytes");
                        requestGroups(connection, VoiceGroupControl.Action.LEAVE, connection.groups.joinedGroup(), "", "");
                    }
                }
            }
        } catch (IOException | IllegalArgumentException error) { dropped.incrementAndGet(); }
    }
    private void processUdp(DatagramPacket datagram) throws IOException, GeneralSecurityException {
        byte[] data = Arrays.copyOf(datagram.getData(), datagram.getLength());
        var envelope = SimpleVoicePackets.clientEnvelope(data, options.mtu());
        var connection = connections.get(envelope.playerId());
        if (connection == null || current(connection.playerId, connection.sessionId) == null) return;
        if (!connection.allow(options.maxPacketsPerSecond())) { dropped.incrementAndGet(); return; }
        var address = (InetSocketAddress) datagram.getSocketAddress();
        if (connection.address != null && !connection.address.equals(address)) return;
        var input = SimpleVoicePackets.input(SimpleVoicePackets.decrypt(connection.secret, envelope.encrypted()));
        int type = input.readUnsignedByte();
        if (type == SimpleVoicePackets.AUTHENTICATE) {
            UUID player = SimpleVoicePackets.uuid(input), secret = SimpleVoicePackets.uuid(input);
            SimpleVoicePackets.complete(input);
            if (!player.equals(connection.playerId) || !secret.equals(connection.secret)) return;
            connection.address = address; connection.authenticated = true; connection.lastReceived = System.nanoTime();
            sendUdp(connection, SimpleVoicePackets.signal(SimpleVoicePackets.AUTHENTICATED)); return;
        }
        if (!connection.authenticated || !address.equals(connection.address)) return;
        if (type == SimpleVoicePackets.CHECK) {
            SimpleVoicePackets.complete(input);
            if (!connection.ready) {
                var policy = policy(connection); if (policy == null) return;
                connection.ready = true; connected.incrementAndGet();
                register(connection, policy);
                broadcastStates(); log.accept("Simple Voice Chat connected: " + connection.playerId);
            }
            connection.lastReceived = System.nanoTime();
            sendUdp(connection, SimpleVoicePackets.signal(SimpleVoicePackets.CHECKED));
            if (!connection.stateSynchronized) {
                connection.stateSynchronized = true;
                syncGroups(connection, true); sendStates(connection);
                queueJoined(connection);
                if (groupRequests != null) requestGroups(connection, VoiceGroupControl.Action.LIST, null, "", "");
            }
            return;
        }
        if (type == SimpleVoicePackets.KEEP_ALIVE) {
            SimpleVoicePackets.complete(input); connection.lastReceived = System.nanoTime(); return;
        }
        if (type == SimpleVoicePackets.PING) {
            byte[] plain = SimpleVoicePackets.encode(output -> {
                output.writeByte(type); SimpleVoicePackets.uuid(output, SimpleVoicePackets.uuid(input)); output.writeLong(input.readLong());
            });
            SimpleVoicePackets.complete(input); connection.lastReceived = System.nanoTime(); sendUdp(connection, plain); return;
        }
        if (!connection.ready || type != SimpleVoicePackets.MIC) return;
        byte[] opus = SimpleVoicePackets.bytes(input, 1275);
        long sequence = input.readLong(); int whisper = input.readUnsignedByte(); SimpleVoicePackets.complete(input);
        if (whisper > 1 || sequence < 0 || sequence <= connection.lastSequence) return;
        if (opus.length != 0 && !compatibleOpus(opus)) { dropped.incrementAndGet(); return; }
        connection.lastReceived = System.nanoTime(); connection.lastSequence = sequence;
        double distance = whisper == 1 ? Math.max(1, options.maxDistance() / 2.0) : options.maxDistance();
        synchronized (hub) {
            if (!scopeCurrent(connection)) return;
            hub.send(connection, opus.length == 0 ? LiveVoiceFrame.end(connection.playerId, connection.sessionId, sequence, distance)
                    : new LiveVoiceFrame(connection.playerId, connection.sessionId, sequence, distance, opus));
        }
    }
    static boolean compatibleOpus(byte[] opus) {
        try { return opus.length <= 1275 && OpusPacketInfo.getNumEncodedChannels(opus, 0) == 1
                && OpusPacketInfo.getNumSamples(opus, 0, opus.length, 48000) == 960; }
        catch (Exception error) { return false; }
    }
    private void deliver(Connection connection, LiveVoiceHub.Delivery delivery) {
        synchronized (hub) {
            if (!connection.ready || !scopeCurrent(connection) || current(connection.playerId, connection.sessionId) == null
                    || !hub.canDeliver(connection, delivery)) return;
            var frame = delivery.frame();
            UUID deliveryScope = hub.deliveryScope(delivery);
            if (deliveryScope != null) {
                if (connection.groups.joinedGroup() == null) return;
                UUID scope = deliveryScope;
                if (!Objects.equals(scope, connection.groups.audioScopeId())) return;
                UUID channel = UUID.nameUUIDFromBytes(("dm-svc-group:" + scope + ":" + delivery.source().sourceId()).getBytes(StandardCharsets.UTF_8));
                sendUdp(connection, SimpleVoicePackets.groupSound(channel, frame.playerId(), frame.opus(), frame.sequence()));
            } else sendUdp(connection, SimpleVoicePackets.sound(delivery.source().sourceId(), frame.playerId(), frame.opus(), frame.sequence(),
                    (float) Math.min(options.maxDistance(), frame.distance()), frame.distance() < options.maxDistance()));
        }
    }
    private boolean scopeCurrent(Connection connection) {
        UUID actual = hub.audioScopeForPlayer(connection.playerId, connection.sessionId);
        return connection.groups.joinedGroup() == null ? actual == null
                : connection.groups.audioScopeId() != null && connection.groups.audioScopeId().equals(actual);
    }
    private List<SimpleVoicePackets.PlayerState> playerStates(Connection viewer) {
        var groups = new HashMap<UUID, UUID>();
        for (var group : viewer.groups.groups()) for (var member : group.members()) groups.put(member.playerId(), group.id());
        return players.get().values().stream().map(player -> {
            var source = hub.sourceForPlayer(player.session().playerId());
            return new SimpleVoicePackets.PlayerState(player.session().playerId(), player.name(),
                    source != null && !source.session().receivingAllowed(), source == null, groups.get(player.session().playerId()));
        }).toList();
    }
    private void broadcastStates() {
        for (var connection : connections.values()) broadcastStates(connection);
    }
    private void broadcastStates(Connection connection) {
        var states = playerStates(connection); var latest = new HashMap<UUID, SimpleVoicePackets.PlayerState>();
        for (var state : states) {
            latest.put(state.playerId(), state);
            if (!state.equals(connection.lastStates.get(state.playerId()))) sendTcp(connection, SimpleVoicePackets.STATE, SimpleVoicePackets.state(state));
        }
        for (UUID id : connection.lastStates.keySet()) if (!latest.containsKey(id)) sendTcp(connection, SimpleVoicePackets.REMOVE_STATE, SimpleVoicePackets.removed(id));
        connection.lastStates.clear(); connection.lastStates.putAll(latest);
    }
    private void register(Connection connection, LiveVoiceSession policy) {
        synchronized (hub) {
            hub.register(connection, policy, current(connection.playerId, connection.sessionId).name(),
                    connection.sourceId, delivery -> submit(() -> deliver(connection, delivery)));
            var ready = new HashMap<>(readySources.get()); ready.put(connection.playerId, connection.sourceId);
            readySources.set(Map.copyOf(ready));
        }
    }
    private void requestGroups(Connection connection, VoiceGroupControl.Action action, UUID group, String name, String password) {
        var requests = groupRequests; if (requests == null) return;
        if (action == VoiceGroupControl.Action.CREATE || action == VoiceGroupControl.Action.JOIN || action == VoiceGroupControl.Action.LEAVE)
            connection.pendingGroupAction = true;
        requests.accept(new VoiceGroupControl.Request(connection.playerId, connection.sessionId, action, group, name, password, null));
    }
    private void announceSecret(Connection connection) {
        sendTcp(connection, SimpleVoicePackets.SECRET, SimpleVoicePackets.secret(connection.secret, options.advertisedPort(),
                connection.playerId, options.mtu(), options.maxDistance(), options.publicHost(), groupRequests != null));
    }
    /** SVC MIC has no audience tag. A new UDP secret is mandatory at every group/audio epoch boundary. */
    private void renewTransport(Connection connection) {
        connection.secret = UUID.randomUUID(); connection.sourceId = UUID.randomUUID();
        connection.authenticated = false; connection.address = null; connection.stateSynchronized = false;
        connection.lastSequence = -1; connection.lastReceived = System.nanoTime();
        if (connection.ready) {
            var policy = policy(connection);
            if (policy == null) { remove(connection); return; }
            register(connection, policy);
        }
        announceSecret(connection);
    }
    private void syncGroups(Connection connection, boolean force) {
        var next = new LinkedHashMap<UUID, VoiceGroupControl.Group>();
        for (var group : connection.groups.groups()) next.put(group.id(), group);
        connection.desiredGroups.clear(); connection.desiredGroups.putAll(next);
        if (force) connection.advertisedGroups.clear();
    }
    private void queueJoined(Connection connection) {
        connection.announceJoined = true; announceJoinedIfReady(connection);
    }
    private void announceJoinedIfReady(Connection connection) {
        UUID joined = connection.groups.joinedGroup();
        if (!connection.announceJoined || joined != null && !connection.advertisedGroups.containsKey(joined)) return;
        sendTcp(connection, SimpleVoicePackets.JOINED_GROUP, SimpleVoicePackets.joinedGroup(joined, false));
        connection.announceJoined = false;
    }
    /** Lazy per-viewer reconciliation keeps even a 512-room catalogue below Paper's bounded outbox budget. */
    private void flushGroups() {
        long now = System.nanoTime(); if (now < nextGroupSync) return;
        nextGroupSync = now + 20_000_000L;
        var clients = List.copyOf(connections.values()); if (clients.isEmpty()) return;
        int idle = 0;
        for (int budget = 16; budget > 0 && idle < clients.size();) {
            var client = clients.get(Math.floorMod(groupSyncCursor++, clients.size()));
            if (flushGroup(client)) { budget--; idle = 0; } else idle++;
            announceJoinedIfReady(client);
        }
    }
    private boolean flushGroup(Connection connection) {
        var removals = connection.advertisedGroups.keySet().iterator();
        while (removals.hasNext()) {
            UUID old = removals.next();
            if (!connection.desiredGroups.containsKey(old)) {
                sendTcp(connection, SimpleVoicePackets.REMOVE_GROUP, SimpleVoicePackets.removed(old)); removals.remove(); return true;
            }
        }
        var joined = connection.desiredGroups.get(connection.groups.joinedGroup());
        if (joined != null && advertiseGroup(connection, joined)) return true;
        for (var group : connection.desiredGroups.values()) if (advertiseGroup(connection, group)) return true;
        return false;
    }
    private boolean advertiseGroup(Connection connection, VoiceGroupControl.Group group) {
        var previous = connection.advertisedGroups.get(group.id());
        if (previous != null && previous.name().equals(group.name()) && previous.passwordProtected() == group.passwordProtected()) return false;
        sendTcp(connection, SimpleVoicePackets.ADD_GROUP, SimpleVoicePackets.addGroup(group.id(), group.name(), group.passwordProtected(), group.voiceMode().ordinal()));
        connection.advertisedGroups.put(group.id(), group); return true;
    }
    private void sendStates(Connection connection) {
        var states = playerStates(connection);
        sendTcp(connection, SimpleVoicePackets.STATES, SimpleVoicePackets.states(states.subList(0, Math.min(256, states.size()))));
        for (int i = 256; i < states.size(); i++) sendTcp(connection, SimpleVoicePackets.STATE, SimpleVoicePackets.state(states.get(i)));
    }
    private void sendTcp(Connection connection, String channel, byte[] payload) {
        if (current(connection.playerId, connection.sessionId) != null && payload.length <= 32766)
            tcp.accept(new Outbound(connection.playerId, connection.sessionId, channel, payload));
    }
    private void sendUdp(Connection connection, byte[] plain) {
        if (connection.address == null || current(connection.playerId, connection.sessionId) == null) return;
        try {
            byte[] data = SimpleVoicePackets.serverDatagram(connection.secret, plain);
            if (data.length <= options.mtu()) socket.send(new DatagramPacket(data, data.length, connection.address));
            else dropped.incrementAndGet();
        } catch (IOException | GeneralSecurityException error) { if (!closed) dropped.incrementAndGet(); }
    }
    private void maintain() {
        long now = System.nanoTime(); if (now < nextMaintenance) return;
        nextMaintenance = now + 1_000_000_000L;
        for (var connection : List.copyOf(connections.values())) {
            if (now - connection.lastReceived > options.sessionTimeoutSeconds() * 1_000_000_000L) remove(connection);
            else if (connection.authenticated) sendUdp(connection, SimpleVoicePackets.signal(SimpleVoicePackets.KEEP_ALIVE));
        }
        broadcastStates();
    }
    private void remove(Connection connection) {
        synchronized (hub) {
            if (connection.ready) { hub.disconnect(connection, connection.playerId, connection.sessionId); connected.decrementAndGet(); }
            var ready = new HashMap<>(readySources.get()); ready.remove(connection.playerId, connection.sourceId);
            readySources.set(Map.copyOf(ready));
        }
        connection.ready = false; connections.remove(connection.playerId, connection);
    }
    @Override public void close() {
        closed = true; socket.close();
        if (Thread.currentThread() != worker) {
            try { worker.join(1500); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
        players.set(Map.of());
    }
    private static final class Connection {
        final UUID playerId, sessionId;
        UUID secret = UUID.randomUUID(), sourceId = UUID.randomUUID();
        final long lastRequest;
        InetSocketAddress address;
        boolean authenticated, ready, disabled, stateSynchronized, pendingGroupAction, announceJoined;
        long lastSequence = -1, lastReceived, window;
        int packets, groupRequests;
        long groupWindow;
        VoiceGroupControl.Snapshot groups = new VoiceGroupControl.Snapshot(List.of(), null, null, "");
        final Map<UUID, VoiceGroupControl.Group> advertisedGroups = new LinkedHashMap<>();
        final Map<UUID, VoiceGroupControl.Group> desiredGroups = new LinkedHashMap<>();
        final Map<UUID, SimpleVoicePackets.PlayerState> lastStates = new HashMap<>();
        Connection(Player player, long now) { playerId = player.session().playerId(); sessionId = player.session().sessionId(); lastRequest = now; lastReceived = now; }
        boolean allow(int limit) {
            long now = System.nanoTime(); if (now - window >= 1_000_000_000L) { window = now; packets = 0; }
            return ++packets <= limit;
        }
        boolean allowGroupRequest() {
            long now = System.nanoTime();
            if (now - groupWindow >= 1_000_000_000L) { groupWindow = now; groupRequests = 0; }
            return ++groupRequests <= 8;
        }
    }
}
