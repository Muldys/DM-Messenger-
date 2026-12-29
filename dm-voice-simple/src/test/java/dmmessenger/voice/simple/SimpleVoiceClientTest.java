package dmmessenger.voice.simple;

import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceFrame;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.DatagramSocket;
import java.net.DatagramPacket;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Socket and codec tests require no Minecraft instance or audio device. */
@Timeout(15)
class SimpleVoiceClientTest {
    private static final byte[] OPUS = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe};
    private final List<AutoCloseable> resources = new ArrayList<>();

    @AfterEach void close() throws Exception {
        for (int i = resources.size() - 1; i >= 0; i--) resources.get(i).close();
    }

    @Test void authenticatesAndExchangesAudioAndEndMarkersWithRealServer() throws Exception {
        var fixture = connected();
        assertTrue(fixture.client.sendAudio(OPUS));
        var sent = fixture.fromClient.poll(3, TimeUnit.SECONDS);
        assertNotNull(sent); assertArrayEquals(OPUS, sent.frame().opus());
        assertEquals(fixture.local.playerId(), sent.source().session().playerId());
        fixture.client.endAudio();
        var ended = fixture.fromClient.poll(3, TimeUnit.SECONDS);
        assertNotNull(ended); assertEquals(LiveVoiceFrame.Kind.END, ended.frame().kind());

        fixture.hub.send(fixture.peerOwner, new LiveVoiceFrame(fixture.remote.playerId(), fixture.remote.sessionId(), 1, 32, OPUS));
        var received = fixture.audio.poll(3, TimeUnit.SECONDS);
        assertNotNull(received); assertEquals(fixture.remote.playerId(), received.sourcePlayerId());
        assertEquals(32, received.distance()); assertFalse(received.groupAudio()); assertArrayEquals(OPUS, received.opus());
        fixture.hub.send(fixture.peerOwner, LiveVoiceFrame.end(fixture.remote.playerId(), fixture.remote.sessionId(), 2, 32));
        var end = fixture.ends.poll(3, TimeUnit.SECONDS);
        assertNotNull(end); assertEquals(received.sourceSessionId(), end.sourceSessionId());
        assertEquals(2, end.sequence());
        // Longer than multiple advertised keepalive intervals; neither side has audio activity.
        await(() -> fixture.server.connectedPlayers() == 1);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(850);
        while (System.nanoTime() < deadline) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        assertTrue(fixture.client.ready()); assertEquals(1, fixture.server.connectedPlayers());
    }

    @Test void localMuteAndDeafenAreImmediateAndMicrophoneStateDoesNotDisableReceiving() throws Exception {
        var fixture = connected();
        fixture.client.setState(true, false);
        assertFalse(fixture.client.sendAudio(OPUS));
        fixture.hub.send(fixture.peerOwner, new LiveVoiceFrame(fixture.remote.playerId(), fixture.remote.sessionId(), 1, 32, OPUS));
        assertNotNull(fixture.audio.poll(3, TimeUnit.SECONDS));
        fixture.client.setState(false, true);
        assertFalse(fixture.client.sendAudio(OPUS));
        fixture.hub.send(fixture.peerOwner, new LiveVoiceFrame(fixture.remote.playerId(), fixture.remote.sessionId(), 2, 32, OPUS));
        assertNull(fixture.audio.poll(150, TimeUnit.MILLISECONDS));
        fixture.client.setState(false, false);
        assertTrue(fixture.client.sendAudio(OPUS));
        assertNotNull(fixture.fromClient.poll(3, TimeUnit.SECONDS));
        fixture.client.close(); assertFalse(fixture.client.ready()); assertFalse(fixture.client.sendAudio(OPUS));
    }

    @Test void rejectsUnsupportedFramesAndInvalidControlWithoutDisruptingReadyConnection() throws Exception {
        var fixture = connected();
        assertFalse(fixture.client.sendAudio(new byte[0]));
        assertFalse(fixture.client.sendAudio(new byte[1276]));
        // Stereo packet and non-20-ms framing must never reach the mono DM decoder.
        assertFalse(fixture.client.sendAudio(new byte[]{(byte) 0xfc, (byte) 0xff, (byte) 0xfe}));
        long before = fixture.client.droppedPackets();
        assertTrue(fixture.client.acceptTcp(SimpleVoicePackets.SECRET, new byte[7], "127.0.0.1"));
        await(() -> fixture.client.droppedPackets() > before);
        assertTrue(fixture.client.ready()); assertFalse(fixture.client.serverMuted());
        assertFalse(fixture.client.acceptTcp("voicechat:unknown", new byte[0], "127.0.0.1"));
        assertFalse(fixture.client.acceptTcp(SimpleVoicePackets.SECRET, new byte[65_537], "127.0.0.1"));
    }

    @Test void voiceAddressSupportsOfficialHostAndPortFormsButRejectsUrlsAndCredentials() throws Exception {
        assertEquals(new SimpleVoiceClient.Address("game.example", 24454), SimpleVoiceClient.address("", "game.example", 24454));
        assertEquals(new SimpleVoiceClient.Address("game.example", 5555), SimpleVoiceClient.address("5555", "game.example", 24454));
        assertEquals(new SimpleVoiceClient.Address("voice.example", 24454), SimpleVoiceClient.address("voice.example", "game.example", 24454));
        assertEquals(new SimpleVoiceClient.Address("::1", 5555), SimpleVoiceClient.address("[::1]:5555", "game.example", 24454));
        for (String host : List.of("user@voice.example", "file:///secret", "voice.example/path", "voice.example?x=1", "voice.example#x", "0", "65536"))
            assertThrows(java.io.IOException.class, () -> SimpleVoiceClient.address(host, "game.example", 24454), host);
    }

    @Test void consumesOfficial263SoundFixtureAndResetsStreamsOnRenewedSecret() throws Exception {
        // Generated with PlayerSoundPacket from the actual voicechat-fabric-2.6.28+26.3 JAR.
        byte[] sound = HexFormat.of().parseHex("02ffeeddccbbaa9988776655443322110000112233445566778899aabbccddeeff03f8fffe00000000000000074200000001");
        UUID local = UUID.randomUUID(), firstSecret = UUID.randomUUID(), renewedSecret = UUID.randomUUID();
        var frames = new LinkedBlockingQueue<SimpleVoiceClient.AudioFrame>();
        var client = new SimpleVoiceClient(ignored -> { }, frames::offer, ignored -> { }, ignored -> { });
        resources.add(client); client.setLocalPlayer(local);
        try (var socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            socket.setSoTimeout(3000);
            client.acceptTcp(SimpleVoicePackets.SECRET,
                    SimpleVoicePackets.secret(firstSecret, socket.getLocalPort(), local, 1400, 32, ""), "127.0.0.1");
            var endpoint = authenticate(socket, local, firstSecret);
            await(client::ready);
            send(socket, endpoint, firstSecret, sound);
            var first = frames.poll(3, TimeUnit.SECONDS); assertNotNull(first);
            assertEquals(UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"), first.sourcePlayerId());
            assertEquals(7, first.sequence()); assertEquals(32, first.distance()); assertArrayEquals(OPUS, first.opus());
            send(socket, endpoint, firstSecret, sound);
            assertNull(frames.poll(120, TimeUnit.MILLISECONDS), "Repeated sequence must not play twice");

            client.acceptTcp(SimpleVoicePackets.SECRET,
                    SimpleVoicePackets.secret(renewedSecret, socket.getLocalPort(), local, 1400, 32, ""), "127.0.0.1");
            endpoint = authenticate(socket, local, renewedSecret); await(client::ready);
            send(socket, endpoint, firstSecret, sound);
            assertNull(frames.poll(120, TimeUnit.MILLISECONDS), "Old session packet must not play after renewal");
            send(socket, endpoint, renewedSecret, sound);
            var renewed = frames.poll(3, TimeUnit.SECONDS); assertNotNull(renewed);
            assertNotEquals(first.sourceSessionId(), renewed.sourceSessionId());
        }
    }

    private static InetSocketAddress authenticate(DatagramSocket socket, UUID local, UUID key) throws Exception {
        var packet = new DatagramPacket(new byte[1500], 1500); socket.receive(packet);
        var address = (InetSocketAddress) packet.getSocketAddress();
        var envelope = SimpleVoicePackets.clientEnvelope(java.util.Arrays.copyOf(packet.getData(), packet.getLength()), 1400);
        assertEquals(local, envelope.playerId());
        var auth = SimpleVoicePackets.input(SimpleVoicePackets.decrypt(key, envelope.encrypted()));
        assertEquals(SimpleVoicePackets.AUTHENTICATE, auth.readUnsignedByte());
        assertEquals(local, SimpleVoicePackets.uuid(auth)); assertEquals(key, SimpleVoicePackets.uuid(auth)); SimpleVoicePackets.complete(auth);
        send(socket, address, key, new byte[]{6});
        packet.setLength(1500); socket.receive(packet);
        envelope = SimpleVoicePackets.clientEnvelope(java.util.Arrays.copyOf(packet.getData(), packet.getLength()), 1400);
        assertArrayEquals(new byte[]{9}, SimpleVoicePackets.decrypt(key, envelope.encrypted()));
        send(socket, address, key, new byte[]{10});
        return address;
    }
    private static void send(DatagramSocket socket, InetSocketAddress target, UUID key, byte[] payload) throws Exception {
        byte[] packet = SimpleVoicePackets.serverDatagram(key, payload);
        socket.send(new DatagramPacket(packet, packet.length, target));
    }

    private Fixture connected() throws Exception {
        int port;
        try (var reservation = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) { port = reservation.getLocalPort(); }
        var hub = new LiveVoiceHub(32);
        var local = session(0); var remote = session(5);
        var clientRef = new AtomicReference<SimpleVoiceClient>();
        var server = new SimpleVoiceServer(new LiveVoiceOptions(true, "127.0.0.1", port, "127.0.0.1", 0, 32, 1400, 250, 30), hub,
                message -> { if (message.playerId().equals(local.playerId())) clientRef.get().acceptTcp(message.channel(), message.payload(), "127.0.0.1"); }, ignored -> { });
        resources.add(server);
        server.publishPlayers(List.of(new SimpleVoiceServer.Player(local, "DM"), new SimpleVoiceServer.Player(remote, "Peer")));
        Object peerOwner = new Object(); var fromClient = new LinkedBlockingQueue<LiveVoiceHub.Delivery>();
        hub.register(peerOwner, remote, "Peer", UUID.randomUUID(), fromClient::offer);
        var audio = new LinkedBlockingQueue<SimpleVoiceClient.AudioFrame>(); var ends = new LinkedBlockingQueue<SimpleVoiceClient.StreamEnd>();
        var client = new SimpleVoiceClient(message -> server.receiveTcp(local.playerId(), local.sessionId(), message.channel(), message.payload()),
                audio::offer, ends::offer, ignored -> { });
        clientRef.set(client); resources.add(client);
        client.setLocalPlayer(local.playerId()); client.requestSecret(); await(client::ready);
        return new Fixture(server, client, hub, local, remote, peerOwner, fromClient, audio, ends);
    }

    private static LiveVoiceSession session(int x) {
        return new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), "world", x, 0, 0, true, true, false, false);
    }
    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
        assertTrue(condition.getAsBoolean(), "Timed out waiting for transport");
    }
    private record Fixture(SimpleVoiceServer server, SimpleVoiceClient client, LiveVoiceHub hub, LiveVoiceSession local,
                           LiveVoiceSession remote, Object peerOwner, LinkedBlockingQueue<LiveVoiceHub.Delivery> fromClient,
                           LinkedBlockingQueue<SimpleVoiceClient.AudioFrame> audio, LinkedBlockingQueue<SimpleVoiceClient.StreamEnd> ends) { }
}
