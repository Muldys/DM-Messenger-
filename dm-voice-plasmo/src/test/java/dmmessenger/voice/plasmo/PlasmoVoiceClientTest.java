package dmmessenger.voice.plasmo;

import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Real UDP checks for the DM transport pair; does not claim microphone or external client testing. */
@Timeout(20)
class PlasmoVoiceClientTest {
    @Test void serverMuteIndicatorTracksOnlyTheLocalPlayersState() {
        UUID self = UUID.randomUUID(), other = UUID.randomUUID();
        try (var transport = new PlasmoVoiceClient(packet -> { }, frame -> { }, end -> { }, log -> { })) {
            transport.setLocalPlayer(self);
            var muted = new su.plo.voice.proto.data.player.VoicePlayerInfo(self, "Self", true, false, false);
            transport.acceptTcp(su.plo.voice.proto.packets.tcp.PacketTcpCodec.encode(
                    new su.plo.voice.proto.packets.tcp.clientbound.PlayerInfoUpdatePacket(muted)), "127.0.0.1");
            await(transport::serverMuted);
            var unmuted = new su.plo.voice.proto.data.player.VoicePlayerInfo(self, "Self", false, false, false);
            var mutedOther = new su.plo.voice.proto.data.player.VoicePlayerInfo(other, "Other", true, false, false);
            transport.acceptTcp(su.plo.voice.proto.packets.tcp.PacketTcpCodec.encode(
                    new su.plo.voice.proto.packets.tcp.clientbound.PlayerListPacket(List.of(unmuted, mutedOther))), "127.0.0.1");
            await(() -> !transport.serverMuted());
        }
    }
    private final Map<UUID, Client> clients = new ConcurrentHashMap<>();
    private final List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private PlasmoVoiceServer server;

    @Test void serverMuteChangesReachTheConnectedClientWithoutReconnecting() throws Exception {
        start();
        Client alice = addClient("Alice", 0);
        connect();
        assertFalse(alice.transport.serverMuted());
        var old = alice.player;
        var muted = new LiveVoiceSession(old.playerId(), old.sessionId(), old.world(), old.x(), old.y(), old.z(),
                true, true, true, false);
        server.publishPlayers(List.of(new PlasmoVoiceServer.Player(muted, alice.name)));
        await(alice.transport::serverMuted);
        server.publishPlayers(List.of(new PlasmoVoiceServer.Player(old, alice.name)));
        await(() -> !alice.transport.serverMuted());
    }

    @AfterEach void close() {
        for (Client client : clients.values()) client.transport.close();
        if (server != null) server.close();
        assertTrue(logs.stream().noneMatch(value -> value.contains("internal error") || value.contains("client stopped")), logs.toString());
    }

    @Test void dmClientNegotiatesAudioBothWaysAndEndThenReconnectsWithNewSource() throws Exception {
        start();
        Client alice = addClient("Alice", 0);
        Client bob = addClient("Bob", 5);
        connect();
        assertTrue(alice.transport.ready());
        assertTrue(bob.transport.ready());

        byte[] frame = {0x78, 0x11, 0x22, 0x33};
        var received = deliver(alice, bob, frame);
        assertEquals(alice.player.playerId(), received.sourcePlayerId());
        assertEquals(32, received.distance());
        assertArrayEquals(frame, received.opus());
        byte[] copy = received.opus(); copy[0] = 0;
        assertEquals(0x78, received.opus()[0]);

        deliver(bob, alice, new byte[]{8, 7, 6});
        bob.ends.clear();
        alice.transport.endAudio();
        var ended = bob.ends.poll(3, TimeUnit.SECONDS);
        assertNotNull(ended);
        assertEquals(alice.player.playerId(), ended.sourcePlayerId());
        assertEquals(received.sourceSessionId(), ended.sourceSessionId());
        assertTrue(ended.sequence() > received.sequence());

        bob.frames.clear();
        // Explicit new player-info negotiation replaces token/source without a Minecraft reconnect.
        alice.transport.acceptTcp(su.plo.voice.proto.packets.tcp.PacketTcpCodec.encode(
                new su.plo.voice.proto.packets.tcp.clientbound.PlayerInfoRequestPacket()), "127.0.0.1");
        await(() -> bob.ends.stream().anyMatch(value -> value.sourceSessionId().equals(received.sourceSessionId())));
        await(alice.transport::ready);
        bob.frames.clear();
        var renewed = deliver(alice, bob, frame);
        assertNotEquals(received.sourceSessionId(), renewed.sourceSessionId());
        assertEquals(alice.player.playerId(), renewed.sourcePlayerId());
    }

    @Test void localMuteDeafenMalformedInputAndClosedClientKeepTransportBoundaries() throws Exception {
        start();
        Client alice = addClient("Alice", 0);
        Client bob = addClient("Bob", 5);
        connect();
        assertFalse(alice.transport.sendAudio(new byte[0]));
        assertFalse(alice.transport.sendAudio(new byte[4097]));
        assertFalse(alice.transport.acceptTcp(new byte[0], "127.0.0.1"));
        alice.transport.acceptTcp(new byte[]{127, 0, 0, 0}, "127.0.0.1");
        alice.transport.setState(true, false);
        assertFalse(alice.transport.sendAudio(new byte[]{1, 2, 3}));
        alice.transport.setState(false, true);
        assertFalse(alice.transport.sendAudio(new byte[]{1, 2, 3}));
        alice.transport.setState(false, false);
        assertArrayEquals(new byte[]{1, 2, 3}, deliver(alice, bob, new byte[]{1, 2, 3}).opus());
        alice.transport.close();
        assertFalse(alice.transport.ready());
        assertFalse(alice.transport.sendAudio(new byte[]{1, 2, 3}));
        assertFalse(alice.transport.acceptTcp(new byte[]{1}, "127.0.0.1"));
    }

    private void start() throws Exception {
        int port;
        try (var reservation = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            port = reservation.getLocalPort();
        }
        server = new PlasmoVoiceServer(new LiveVoiceOptions(true, "127.0.0.1", port, "", 0,
                32, 1024, 250, 30), UUID.randomUUID(), outbound -> {
            Client client = clients.get(outbound.playerId());
            if (client != null) client.transport.acceptTcp(outbound.payload(), "127.0.0.1");
        }, logs::add);
    }

    private Client addClient(String name, double x) {
        var player = new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), "world", x, 0, 0,
                true, true, false, false);
        var frames = new LinkedBlockingQueue<PlasmoVoiceClient.AudioFrame>();
        var ends = new LinkedBlockingQueue<PlasmoVoiceClient.StreamEnd>();
        var transport = new PlasmoVoiceClient(payload -> server.receiveTcp(player.playerId(), player.sessionId(), payload),
                frames::offer, ends::offer, logs::add);
        transport.setLocalPlayer(player.playerId());
        var client = new Client(player, name, transport, frames, ends);
        clients.put(player.playerId(), client);
        return client;
    }

    private void connect() {
        server.publishPlayers(clients.values().stream().map(client -> new PlasmoVoiceServer.Player(client.player, client.name)).toList());
        for (Client client : clients.values()) server.requestPlayerInfo(client.player.playerId(), client.player.sessionId());
        await(() -> clients.values().stream().allMatch(client -> client.transport.ready()));
    }

    private PlasmoVoiceClient.AudioFrame deliver(Client sender, Client receiver, byte[] frame) throws InterruptedException {
        // The first datagram may trigger a TCP metadata request; later datagrams use its source cache.
        for (int attempt = 0; attempt < 30; attempt++) {
            assertTrue(sender.transport.sendAudio(frame));
            var received = receiver.frames.poll(100, TimeUnit.MILLISECONDS);
            if (received != null) return received;
        }
        fail("No voice frame delivered; logs=" + logs + ", server drops=" + server.droppedPackets()
                + ", client drops=" + receiver.transport.droppedPackets());
        return null;
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) LockSupport.parkNanos(5_000_000);
        assertTrue(condition.getAsBoolean(), "Timed out waiting for live transport state");
    }

    private record Client(LiveVoiceSession player, String name, PlasmoVoiceClient transport,
                          LinkedBlockingQueue<PlasmoVoiceClient.AudioFrame> frames,
                          LinkedBlockingQueue<PlasmoVoiceClient.StreamEnd> ends) { }
}
