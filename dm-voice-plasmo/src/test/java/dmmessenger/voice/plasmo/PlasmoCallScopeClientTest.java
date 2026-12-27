package dmmessenger.voice.plasmo;

import com.google.common.io.ByteStreams;
import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.call.VoiceConversation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import su.plo.voice.proto.data.player.VoicePlayerInfo;
import su.plo.voice.proto.packets.Packet;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.tcp.PacketTcpCodec;
import su.plo.voice.proto.packets.tcp.clientbound.ConnectionPacket;
import su.plo.voice.proto.packets.tcp.clientbound.PlayerInfoUpdatePacket;
import su.plo.voice.proto.packets.udp.PacketUdpCodec;
import su.plo.voice.proto.packets.udp.clientbound.SourceAudioPacket;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Real UDP including a delaying relay; no microphone, sound device or upstream client is used. */
@Timeout(25)
class PlasmoCallScopeClientTest {
    private static final byte[] OPUS = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe};
    private final LiveVoiceHub hub = new LiveVoiceHub(32, true);
    private final Map<UUID, Client> clients = new ConcurrentHashMap<>();
    private final List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private PlasmoVoiceServer server;
    private InetSocketAddress endpoint;

    @AfterEach void close() {
        for (Client client : clients.values()) client.transport.close();
        if (server != null) server.close();
        for (Client client : clients.values()) if (client.proxy != null) client.proxy.close();
        assertTrue(logs.stream().noneMatch(value -> value.contains("internal error") || value.contains("client stopped")), logs.toString());
    }

    @Test void delayedPrivateFramesAndMetadataAreRejectedAfterEndAndAfterRejoiningTheSameRoom() throws Exception {
        start(); Client alice = addClient("Alice", 0, false), bob = addClient("Bob", 5, true), outsider = addClient("Outside", 1, false);
        connect(); UUID room = UUID.randomUUID(); publishRoom(room, alice, bob);
        UUID epoch = hub.audioScope(room); scopes(epoch, alice, bob);
        var first = deliver(alice, bob); assertEquals(epoch, first.conversationScopeId());
        assertTrue(outsider.frames.isEmpty());
        bob.proxy.captureNext(); assertTrue(alice.transport.sendAudio(OPUS));
        await(() -> bob.proxy.delayed.get() != null);
        bob.frames.clear();

        hub.publishConversations(List.of());
        alice.transport.setConversationScope(null, Set.of()); bob.transport.setConversationScope(null, Set.of());
        injectLateMetadata(bob, alice, first.sourceSessionId(), epoch); barrier(bob);
        bob.proxy.replay(); assertNoFrame(bob);

        publishRoom(room, alice); publishRoom(room, alice, bob);
        UUID rejoinedEpoch = hub.audioScope(room); assertNotEquals(epoch, rejoinedEpoch);
        scopes(rejoinedEpoch, alice, bob); barrier(bob);
        injectLateMetadata(bob, alice, first.sourceSessionId(), epoch); barrier(bob);
        bob.proxy.replay(); assertNoFrame(bob);
        var current = deliver(alice, bob);
        assertEquals(rejoinedEpoch, current.conversationScopeId());
        assertNotEquals(first.sourceSessionId(), current.sourceSessionId());
        assertArrayEquals(OPUS, current.opus()); assertTrue(outsider.frames.isEmpty());

        bob.ends.clear(); alice.transport.endAudio();
        var end = bob.ends.poll(3, TimeUnit.SECONDS); assertNotNull(end);
        assertEquals(rejoinedEpoch, end.conversationScopeId()); assertEquals(current.sourceSessionId(), end.sourceSessionId());
    }

    @Test void activePrivateReceiverRejectsProximityAndAFormerlyAllowedSpeaker() throws Exception {
        start(); Client alice = addClient("Alice", 0, false), bob = addClient("Bob", 5, true);
        connect(); UUID room = UUID.randomUUID(); publishRoom(room, alice, bob);
        UUID epoch = hub.audioScope(room); scopes(epoch, alice, bob);
        var first = deliver(alice, bob);
        bob.proxy.captureNext(); assertTrue(alice.transport.sendAudio(OPUS));
        await(() -> bob.proxy.delayed.get() != null);
        bob.frames.clear();
        bob.transport.setConversationScope(epoch, Set.of());
        injectLateMetadata(bob, alice, first.sourceSessionId(), epoch); barrier(bob);
        bob.proxy.replay(); assertNoFrame(bob);

        bob.transport.setConversationScope(epoch, Set.of(alice.player.playerId()));
        assertEquals(epoch, deliver(alice, bob).conversationScopeId());
        hub.publishConversations(List.of()); alice.transport.setConversationScope(null, Set.of());
        bob.frames.clear();
        for (int i = 0; i < 3; i++) { assertTrue(alice.transport.sendAudio(OPUS)); assertNoFrame(bob); }
        bob.transport.setConversationScope(null, Set.of());
        assertNull(deliver(alice, bob).conversationScopeId());
    }

    private void start() throws Exception {
        int port;
        try (var reservation = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) { port = reservation.getLocalPort(); }
        endpoint = new InetSocketAddress("127.0.0.1", port);
        server = new PlasmoVoiceServer(new LiveVoiceOptions(true, "127.0.0.1", port, "", 0, 32, 1024, 250, 30),
                UUID.randomUUID(), outbound -> {
                    Client client = clients.get(outbound.playerId()); if (client == null) return;
                    byte[] data = outbound.payload();
                    if (client.proxy != null) try {
                        Packet<?> decoded = PacketTcpCodec.decode(ByteStreams.newDataInput(data), PacketDirection.CLIENT).orElseThrow();
                        if (decoded instanceof ConnectionPacket connection) data = PacketTcpCodec.encode(
                                new ConnectionPacket(connection.getSecret(), "127.0.0.1", client.proxy.port()));
                    } catch (Exception error) { throw new IllegalStateException(error); }
                    client.transport.acceptTcp(data, "127.0.0.1");
                }, logs::add, hub);
    }
    private Client addClient(String name, double x, boolean delayedReceiver) throws Exception {
        var player = new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), "world", x, 0, 0, true, true, false, false);
        var frames = new LinkedBlockingQueue<PlasmoVoiceClient.AudioFrame>();
        var ends = new LinkedBlockingQueue<PlasmoVoiceClient.StreamEnd>();
        var proxy = delayedReceiver ? new DelayingRelay(endpoint) : null;
        var transport = new PlasmoVoiceClient(data -> server.receiveTcp(player.playerId(), player.sessionId(), data),
                frames::offer, ends::offer, logs::add);
        transport.setLocalPlayer(player.playerId());
        var client = new Client(player, name, transport, frames, ends, proxy); clients.put(player.playerId(), client); return client;
    }
    private void connect() {
        server.publishPlayers(clients.values().stream().map(c -> new PlasmoVoiceServer.Player(c.player, c.name)).toList());
        for (Client client : clients.values()) server.requestPlayerInfo(client.player.playerId(), client.player.sessionId());
        await(() -> clients.values().stream().allMatch(c -> c.transport.ready()));
    }
    private void publishRoom(UUID id, Client... participants) {
        Map<UUID, VoiceConversation.Participant> members = new java.util.LinkedHashMap<>();
        for (Client c : participants) members.put(c.player.playerId(), new VoiceConversation.Participant(c.player.playerId(), c.player.sessionId(), true, true));
        hub.publishConversations(List.of(new VoiceConversation(id, VoiceConversation.Kind.GROUP, 17, members)));
    }
    private void scopes(UUID epoch, Client alice, Client bob) {
        alice.transport.setConversationScope(epoch, Set.of(bob.player.playerId()));
        bob.transport.setConversationScope(epoch, Set.of(alice.player.playerId()));
    }
    private static void injectLateMetadata(Client target, Client speaker, UUID source, UUID epoch) {
        target.transport.acceptTcp(PacketTcpCodec.encode(PlasmoPackets.playerSource(source,
                new VoicePlayerInfo(speaker.player.playerId(), speaker.name, false, false, false), epoch)), "127.0.0.1");
    }
    private static void barrier(Client client) {
        boolean marker = !client.transport.serverMuted();
        client.transport.acceptTcp(PacketTcpCodec.encode(new PlayerInfoUpdatePacket(new VoicePlayerInfo(
                client.player.playerId(), client.name, marker, false, false))), "127.0.0.1");
        await(() -> client.transport.serverMuted() == marker);
    }
    private PlasmoVoiceClient.AudioFrame deliver(Client sender, Client receiver) throws Exception {
        for (int i = 0; i < 30; i++) {
            assertTrue(sender.transport.sendAudio(OPUS)); var frame = receiver.frames.poll(100, TimeUnit.MILLISECONDS);
            if (frame != null) return frame;
        }
        fail("No frame; logs=" + logs + ", server drops=" + server.droppedPackets()); return null;
    }
    private static void assertNoFrame(Client client) throws Exception {
        assertNull(client.frames.poll(250, TimeUnit.MILLISECONDS), "Unexpected private/proximity frame");
    }
    private static void await(BooleanSupplier condition) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < end) LockSupport.parkNanos(2_000_000);
        assertTrue(condition.getAsBoolean(), "Timed out waiting for transport state");
    }
    private record Client(LiveVoiceSession player, String name, PlasmoVoiceClient transport,
                          LinkedBlockingQueue<PlasmoVoiceClient.AudioFrame> frames,
                          LinkedBlockingQueue<PlasmoVoiceClient.StreamEnd> ends, DelayingRelay proxy) { }

    private static final class DelayingRelay implements AutoCloseable {
        final DatagramSocket socket;
        final InetSocketAddress server;
        final AtomicBoolean capture = new AtomicBoolean();
        final AtomicReference<byte[]> delayed = new AtomicReference<>();
        final Thread worker;
        volatile InetSocketAddress client;
        volatile boolean closed;
        DelayingRelay(InetSocketAddress server) throws Exception {
            this.server = server; socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0)); socket.setSoTimeout(25);
            worker = new Thread(this::run, "test-voice-delay-relay"); worker.setDaemon(true); worker.start();
        }
        int port() { return socket.getLocalPort(); }
        void captureNext() { delayed.set(null); capture.set(true); }
        void replay() throws Exception {
            byte[] data = delayed.get(); assertNotNull(data); assertNotNull(client);
            socket.send(new DatagramPacket(data, data.length, client));
        }
        void run() {
            while (!closed) {
                var packet = new DatagramPacket(new byte[2048], 2048);
                try {
                    socket.receive(packet); byte[] data = Arrays.copyOf(packet.getData(), packet.getLength());
                    if (server.equals(packet.getSocketAddress())) {
                        var envelope = PacketUdpCodec.decodeThrowing(ByteStreams.newDataInput(data), PacketDirection.CLIENT);
                        if (envelope.getPacketUntyped() instanceof SourceAudioPacket && capture.compareAndSet(true, false)) { delayed.set(data); continue; }
                        if (client != null) socket.send(new DatagramPacket(data, data.length, client));
                    } else {
                        client = (InetSocketAddress) packet.getSocketAddress(); socket.send(new DatagramPacket(data, data.length, server));
                    }
                } catch (SocketTimeoutException ignored) { }
                catch (Exception error) { if (!closed) throw new IllegalStateException(error); }
            }
        }
        @Override public void close() {
            closed = true; socket.close();
            try { worker.join(500); } catch (InterruptedException error) { Thread.currentThread().interrupt(); }
        }
    }
}
