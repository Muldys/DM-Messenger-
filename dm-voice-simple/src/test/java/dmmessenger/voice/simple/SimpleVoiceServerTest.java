package dmmessenger.voice.simple;

import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceFrame;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.group.VoiceGroupControl;
import dmmessenger.voice.call.VoiceConversation;
import io.github.jaredmdobson.concentus.OpusApplication;
import io.github.jaredmdobson.concentus.OpusEncoder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Real loopback UDP; independent client framing/JCA and real Opus, without audio devices. */
@Timeout(15)
class SimpleVoiceServerTest {
    @Test void nativeGroupRequestsAreAuthenticatedBoundedAndPasswordsRemainUnlogged() throws Exception {
        var requests = new LinkedBlockingQueue<VoiceGroupControl.Request>();
        server.setGroupRequests(requests::offer);
        Client alice = addClient("Alice", 0); handshake(alice);
        // CHECKED is written before the worker requests its initial catalogue. Wait for that callback,
        // rather than racing a queue clear against the remainder of the handshake command.
        var initial = requests.poll(3, TimeUnit.SECONDS); assertNotNull(initial);
        assertEquals(VoiceGroupControl.Action.LIST, initial.action());
        assertEquals(alice.session.sessionId(), initial.sessionId());
        byte[] create = SimpleVoicePackets.encode(out -> {
            SimpleVoicePackets.text(out, "Room"); out.writeBoolean(true); SimpleVoicePackets.text(out, "secret"); out.writeShort(0);
        });
        server.receiveTcp(alice.session.playerId(), UUID.randomUUID(), SimpleVoicePackets.CREATE_GROUP, create);
        assertNull(requests.poll(100, TimeUnit.MILLISECONDS));
        server.receiveTcp(alice.session.playerId(), alice.session.sessionId(), SimpleVoicePackets.CREATE_GROUP, create);
        VoiceGroupControl.Request request;
        do { request = requests.poll(3, TimeUnit.SECONDS); assertNotNull(request); }
        while (request.action() == VoiceGroupControl.Action.LIST);
        assertEquals(VoiceGroupControl.Action.CREATE, request.action());
        assertEquals(alice.session.playerId(), request.playerId()); assertEquals("secret", request.password());
        assertFalse(request.toString().contains("secret"));
        byte[] malformed = Arrays.copyOf(create, create.length + 1);
        server.receiveTcp(alice.session.playerId(), alice.session.sessionId(), SimpleVoicePackets.CREATE_GROUP, malformed);
        assertNull(requests.poll(100, TimeUnit.MILLISECONDS));
    }

    @Test void groupEpochRekeysTransportAndOldMicrophonePacketsCannotLeakBackToProximity() throws Exception {
        server.setGroupRequests(ignored -> { });
        Client alice = addClient("Alice", 0); Peer bob = addPeer("DM", 5); handshake(alice);
        UUID room = UUID.randomUUID();
        hub.publishConversations(List.of(new VoiceConversation(room, VoiceConversation.Kind.GROUP, 7, Map.of(
                alice.session.playerId(), new VoiceConversation.Participant(alice.session.playerId(), alice.session.sessionId(), true, true),
                bob.session.playerId(), new VoiceConversation.Participant(bob.session.playerId(), bob.session.sessionId(), true, true)))));
        var group = new VoiceGroupControl.Group(room, "Room", false, alice.session.playerId(), "Alice", List.of());
        byte[] publicKey = alice.secret.clone(); UUID publicSource = hub.sourceForPlayer(alice.session.playerId()).sourceId();
        // Authority already changed but the adapter snapshot has not: old public input must be dropped.
        sendMic(alice, 1, opus(), false); barrier(alice); assertNoDelivery(bob);
        server.publishGroups(alice.session.playerId(), alice.session.sessionId(),
                new VoiceGroupControl.Snapshot(List.of(group), room, hub.audioScope(room), "OK"));
        acceptRenewedSecret(alice);
        assertFalse(Arrays.equals(publicKey, alice.secret));
        assertNotEquals(publicSource, hub.sourceForPlayer(alice.session.playerId()).sourceId());
        assertTrue(server.connectedSession(alice.session.playerId(), alice.session.sessionId()));
        sendMic(alice, 0, opus(), false); assertArrayEquals(opus(), take(bob).frame().opus());
        relay(bob, 0, opus()); assertEquals(3, awaitPacket(alice, 3)[0]);
        byte[] groupKey = alice.secret.clone();
        hub.publishConversations(List.of());
        // A grouped input is not allowed into proximity even before the next snapshot arrives.
        sendMic(alice, 1, opus(), false); barrier(alice); assertNoDelivery(bob);
        server.publishGroups(alice.session.playerId(), alice.session.sessionId(),
                new VoiceGroupControl.Snapshot(List.of(group), null, null, "OK"));
        acceptRenewedSecret(alice);
        send(alice, mic(2, opus(), false), groupKey); barrier(alice); assertNoDelivery(bob);
        sendMic(alice, 0, opus(), false); assertEquals(0, take(bob).frame().sequence());
    }

    @Test void normalAndOpenRoomsReceiveOutsideVoiceSpatiallyAndOnlyOpenMirrorsTheirMicOutside() throws Exception {
        Client alice = addClient("Member", 0); Peer bob = addPeer("Outside", 5);
        server.setGroupRequests(request -> { }); handshake(alice);
        UUID room = UUID.randomUUID();
        var members = Map.of(alice.session.playerId(), new VoiceConversation.Participant(alice.session.playerId(),alice.session.sessionId(),true,true));
        for (var mode : List.of(dmmessenger.groups.GroupVoiceMode.NORMAL, dmmessenger.groups.GroupVoiceMode.OPEN)) {
            hub.publishConversations(List.of(new VoiceConversation(room,VoiceConversation.Kind.GROUP,7,members,"",mode)));
            var group = new VoiceGroupControl.Group(room,"Room",false,alice.session.playerId(),"Member",List.of(),mode);
            server.publishGroups(alice.session.playerId(),alice.session.sessionId(),
                    new VoiceGroupControl.Snapshot(List.of(group),room,hub.audioScope(room),"OK"));
            acceptRenewedSecret(alice);
            relay(bob,mode.ordinal()+1,opus());
            assertEquals(2,awaitPacket(alice,2)[0],"Outside voice must remain a distance-limited PlayerSoundPacket");
            sendMic(alice,0,opus(),false);
            if (mode == dmmessenger.groups.GroupVoiceMode.OPEN) {
                var delivered = take(bob); assertNull(hub.deliveryScope(delivered));
            } else assertNoDelivery(bob);
        }
    }

    private void acceptRenewedSecret(Client client) throws Exception {
        long deadline = System.nanoTime() + WAIT;
        boolean found = false;
        while (System.nanoTime() < deadline) {
            var message = tcp.poll(30, TimeUnit.MILLISECONDS);
            if (message != null && message.playerId().equals(client.session.playerId()) && message.channel().equals(SimpleVoicePackets.SECRET)) {
                client.secret = reader(message.payload()).readNBytes(16); found = true; break;
            }
        }
        assertTrue(found, "No epoch rekey received");
        send(client, auth(client)); awaitPacket(client, 6); barrier(client);
    }
    private static final long WAIT = TimeUnit.SECONDS.toNanos(3);
    private static final SecureRandom RANDOM = new SecureRandom();
    private final LiveVoiceHub hub = new LiveVoiceHub(32);
    private final LinkedBlockingQueue<SimpleVoiceServer.Outbound> tcp = new LinkedBlockingQueue<>();
    private final Map<UUID, SimpleVoiceServer.Player> players = new LinkedHashMap<>();
    private final List<Client> clients = new ArrayList<>();
    private SimpleVoiceServer server;
    private InetSocketAddress endpoint;

    @BeforeEach void startServer() throws Exception {
        int port;
        try (var reservation = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0))) {
            port = reservation.getLocalPort();
        }
        endpoint = new InetSocketAddress("127.0.0.1", port);
        var options = new LiveVoiceOptions(true, "127.0.0.1", port, "127.0.0.1", 0, 32, 1400, 250, 30);
        server = new SimpleVoiceServer(options, hub, tcp::offer, ignored -> { });
    }

    @AfterEach void closeServer() {
        if (server != null) server.close();
        for (Client client : clients) client.socket.close();
        if (server != null) assertEquals(0, server.connectedPlayers());
    }

    @Test void realUdpAuthenticationConnectionCheckAndKeepAliveCompleteBeforeRouting() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Bob", 5);
        requestSecret(alice);
        send(alice, auth(alice));
        assertArrayEquals(new byte[]{6}, awaitPacket(alice, 6));
        assertEquals(0, server.connectedPlayers());
        sendMic(alice, 0, opus(), false);
        assertNoDelivery(bob);
        send(alice, new byte[]{9});
        assertArrayEquals(new byte[]{10}, awaitPacket(alice, 10));
        await(() -> server.connectedPlayers() == 1);
        sendMic(alice, 0, opus(), false);
        assertEquals(0, take(bob).frame().sequence());
        byte[] keepAlive = awaitPacket(alice, 8);
        assertArrayEquals(new byte[]{8}, keepAlive);
        send(alice, keepAlive);
        barrier(alice);
        assertEquals(1, server.connectedPlayers());
    }

    @Test void simpleAndAnotherTransportExchangeByteIdenticalOpusAndEndMarkersExactlyOnce() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Other transport", 5);
        handshake(alice);
        byte[] encoded = opus();
        assertTrue(SimpleVoiceServer.compatibleOpus(encoded));
        sendMic(alice, 7, encoded, false);
        var received = take(bob);
        assertEquals(alice.session.playerId(), received.frame().playerId());
        assertEquals(alice.session.sessionId(), received.frame().sessionId());
        assertEquals(7, received.frame().sequence());
        assertEquals(LiveVoiceFrame.Kind.AUDIO, received.frame().kind());
        assertArrayEquals(encoded, received.frame().opus());
        assertTrue(hub.canDeliver(bob.owner, received));
        assertNoDelivery(bob);

        assertEquals(1, hub.send(bob.owner, new LiveVoiceFrame(bob.session.playerId(), bob.session.sessionId(), 42, 32, encoded)));
        Sound reply = readSound(awaitPacket(alice, 2));
        assertEquals(bob.source, reply.source());
        assertEquals(bob.session.playerId(), reply.player());
        assertEquals(42, reply.sequence());
        assertEquals(32F, reply.distance());
        assertArrayEquals(encoded, reply.opus());
        assertNoSound(alice);

        sendMic(alice, 8, new byte[0], false);
        var end = take(bob);
        assertEquals(received.source().sourceId(), end.source().sourceId());
        assertEquals(LiveVoiceFrame.Kind.END, end.frame().kind());
        assertEquals(8, end.frame().sequence());
        assertEquals(0, end.frame().opus().length);
        assertEquals(1, hub.send(bob.owner, LiveVoiceFrame.end(bob.session.playerId(), bob.session.sessionId(), 43, 32)));
        Sound reverseEnd = readSound(awaitPacket(alice, 2));
        assertEquals(bob.source, reverseEnd.source());
        assertEquals(43, reverseEnd.sequence());
        assertEquals(0, reverseEnd.opus().length);
        assertNoDelivery(bob);
        assertNoSound(alice);
    }

    @Test void duplicateOldAndNegativeSequencesNeverRelayAndEndDoesNotResetTheSequence() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Bob", 5);
        handshake(alice);
        byte[] encoded = opus();
        sendMic(alice, 5, encoded, false);
        assertEquals(5, take(bob).frame().sequence());
        sendMic(alice, 5, encoded, false);
        sendMic(alice, 4, encoded, false);
        sendMic(alice, -1, encoded, false);
        barrier(alice);
        assertNoDelivery(bob);
        sendMic(alice, 6, new byte[0], false);
        assertEquals(LiveVoiceFrame.Kind.END, take(bob).frame().kind());
        sendMic(alice, 6, encoded, false);
        barrier(alice);
        assertNoDelivery(bob);
        sendMic(alice, 7, encoded, false);
        assertEquals(7, take(bob).frame().sequence());
        assertNoDelivery(bob);
    }

    @Test void currentWorldDistanceMuteAndPermissionsApplyToSimpleMicrophoneFrames() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Bob", 5);
        handshake(alice);
        byte[] encoded = opus();
        sendMic(alice, 1, encoded, false);
        take(bob);
        update(bob, at(bob.session, "nether", 5));
        sendMic(alice, 2, encoded, false);
        assertNoDelivery(bob);
        update(bob, at(bob.session, "world", 33));
        sendMic(alice, 3, encoded, false);
        assertNoDelivery(bob);
        update(bob, at(bob.session, "world", 20));
        sendMic(alice, 4, encoded, true);
        assertNoDelivery(bob);
        update(bob, at(bob.session, "world", 5));
        publish(alice, flags(alice.session, true, true, true, false));
        barrier(alice);
        sendMic(alice, 5, encoded, false);
        assertNoDelivery(bob);
        publish(alice, flags(alice.session, false, true, false, false));
        barrier(alice);
        sendMic(alice, 6, encoded, false);
        assertNoDelivery(bob);
        publish(alice, flags(alice.session, true, true, false, false));
        barrier(alice);
        sendMic(alice, 7, encoded, false);
        assertEquals(7, take(bob).frame().sequence());
    }

    @Test void updateStateDeafenAndServerReceivePolicyPreventOutboundSimpleAudio() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Bob", 5);
        handshake(alice);
        byte[] encoded = opus();
        relay(bob, 1, encoded);
        awaitPacket(alice, 2);
        assertTrue(server.receiveTcp(alice.session.playerId(), alice.session.sessionId(), "voicechat:update_state", new byte[]{1}));
        await(() -> !hub.sourceForPlayer(alice.session.playerId()).session().receivingAllowed());
        relay(bob, 2, encoded);
        assertNoSound(alice);
        assertTrue(server.receiveTcp(alice.session.playerId(), alice.session.sessionId(), "voicechat:update_state", new byte[]{0}));
        await(() -> hub.sourceForPlayer(alice.session.playerId()).session().receivingAllowed());
        publish(alice, flags(alice.session, true, false, false, false));
        barrier(alice);
        relay(bob, 3, encoded);
        assertNoSound(alice);
        publish(alice, flags(alice.session, true, true, false, true));
        barrier(alice);
        relay(bob, 4, encoded);
        assertNoSound(alice);
        publish(alice, flags(alice.session, true, true, false, false));
        barrier(alice);
        relay(bob, 5, encoded);
        assertEquals(5, readSound(awaitPacket(alice, 2)).sequence());
        assertNoSound(alice);
    }

    @Test void gameReconnectChangesSourceAndRejectsPreviousGameSessionAndUdpSecret() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Bob", 5);
        handshake(alice);
        byte[] encoded = opus();
        sendMic(alice, 1, encoded, false);
        var oldDelivery = take(bob);
        UUID oldGameSession = alice.session.sessionId();
        byte[] oldSecret = alice.secret.clone();
        LiveVoiceSession old = alice.session;
        publish(alice, new LiveVoiceSession(old.playerId(), UUID.randomUUID(), old.world(), old.x(), old.y(), old.z(), true, true, false, false));
        await(() -> server.connectedPlayers() == 0);
        assertNull(hub.source(oldDelivery.source().sourceId()));
        assertFalse(hub.canDeliver(bob.owner, oldDelivery));
        tcp.clear();
        assertTrue(server.receiveTcp(old.playerId(), oldGameSession, "voicechat:request_secret", new byte[]{0, 0, 0, 20}));
        assertNoSecret();
        handshake(alice);
        assertFalse(Arrays.equals(oldSecret, alice.secret));
        send(alice, mic(99, encoded, false), oldSecret);
        barrier(alice);
        assertNoDelivery(bob);
        sendMic(alice, 0, encoded, false);
        var fresh = take(bob);
        assertNotEquals(oldDelivery.source().sourceId(), fresh.source().sourceId());
        assertEquals(alice.session.sessionId(), fresh.frame().sessionId());
        assertEquals(0, fresh.frame().sequence());
        assertArrayEquals(encoded, fresh.frame().opus());
        assertNoDelivery(bob);
    }

    @Test void unsuitableCodecFramesAreRejectedWithoutPreventingTheNextValidFrame() throws Exception {
        Client alice = addClient("Alice", 0);
        Peer bob = addPeer("Bob", 5);
        handshake(alice);
        var encoder = new OpusEncoder(48_000, 1, OpusApplication.OPUS_APPLICATION_VOIP);
        byte[] bytes = new byte[1275];
        int length = encoder.encode(new short[480], 0, 480, bytes, 0, bytes.length);
        sendMic(alice, 0, Arrays.copyOf(bytes, length), false);
        sendMic(alice, 1, new byte[1276], false);
        barrier(alice);
        assertNoDelivery(bob);
        sendMic(alice, 2, opus(), false);
        assertEquals(2, take(bob).frame().sequence());
    }

    private Client addClient(String name, double x) throws Exception {
        var session = new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), "world", x, 0, 0, true, true, false, false);
        var client = new Client(session, new DatagramSocket(new InetSocketAddress("127.0.0.1", 0)));
        client.socket.setSoTimeout(50);
        clients.add(client);
        players.put(session.playerId(), new SimpleVoiceServer.Player(session, name));
        server.publishPlayers(players.values());
        return client;
    }
    private Peer addPeer(String name, double x) {
        var session = new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), "world", x, 0, 0, true, true, false, false);
        Peer peer = new Peer(session);
        players.put(session.playerId(), new SimpleVoiceServer.Player(session, name));
        server.publishPlayers(players.values());
        hub.register(peer.owner, session, name, peer.source, peer.deliveries::offer);
        return peer;
    }
    private void update(Peer peer, LiveVoiceSession session) {
        String name = players.get(session.playerId()).name();
        players.put(session.playerId(), new SimpleVoiceServer.Player(session, name));
        server.publishPlayers(players.values());
        assertTrue(hub.update(peer.owner, session));
        peer.session = session;
    }
    private void publish(Client client, LiveVoiceSession session) {
        client.session = session;
        String name = players.get(session.playerId()).name();
        players.put(session.playerId(), new SimpleVoiceServer.Player(session, name));
        server.publishPlayers(players.values());
    }
    private void requestSecret(Client client) throws Exception {
        assertTrue(server.receiveTcp(client.session.playerId(), client.session.sessionId(), "voicechat:request_secret", new byte[]{0, 0, 0, 20}));
        long deadline = System.nanoTime() + WAIT;
        while (System.nanoTime() < deadline) {
            var message = tcp.poll(50, TimeUnit.MILLISECONDS);
            if (message != null && message.playerId().equals(client.session.playerId())
                    && message.sessionId().equals(client.session.sessionId()) && message.channel().equals("voicechat:secret")) {
                var input = reader(message.payload());
                client.secret = input.readNBytes(16);
                assertEquals(16, client.secret.length);
                assertEquals(endpoint.getPort(), input.readInt());
                assertEquals(client.session.playerId(), uuid(input));
                return;
            }
        }
        fail("No secret announcement received");
    }
    private void handshake(Client client) throws Exception {
        requestSecret(client);
        send(client, auth(client));
        awaitPacket(client, 6);
        barrier(client);
        await(() -> hub.sourceForPlayer(client.session.playerId()) != null);
    }
    private void barrier(Client client) throws Exception { send(client, new byte[]{9}); awaitPacket(client, 10); }
    private void sendMic(Client client, long sequence, byte[] opus, boolean whisper) throws Exception { send(client, mic(sequence, opus, whisper)); }
    private static byte[] mic(long sequence, byte[] opus, boolean whisper) throws Exception {
        var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes);
        output.writeByte(1); writeLength(output, opus.length); output.write(opus); output.writeLong(sequence); output.writeBoolean(whisper);
        return bytes.toByteArray();
    }
    private static byte[] auth(Client client) throws Exception {
        var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes);
        output.writeByte(5); uuid(output, client.session.playerId()); output.write(client.secret); return bytes.toByteArray();
    }
    private void send(Client client, byte[] plain) throws Exception { send(client, plain, client.secret); }
    private void send(Client client, byte[] plain, byte[] secret) throws Exception {
        byte[] iv = new byte[12]; RANDOM.nextBytes(iv);
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret, "AES"), new GCMParameterSpec(128, iv));
        var payload = new ByteArrayOutputStream(); payload.write(iv); payload.write(cipher.doFinal(plain));
        var bytes = new ByteArrayOutputStream(); var output = new DataOutputStream(bytes);
        output.writeByte(255); uuid(output, client.session.playerId()); writeLength(output, payload.size()); output.write(payload.toByteArray());
        byte[] datagram = bytes.toByteArray(); client.socket.send(new DatagramPacket(datagram, datagram.length, endpoint));
    }
    private static byte[] receive(Client client) throws Exception {
        var packet = new DatagramPacket(new byte[1500], 1500); client.socket.receive(packet);
        var input = reader(Arrays.copyOf(packet.getData(), packet.getLength()));
        assertEquals(255, input.readUnsignedByte());
        int length = readLength(input); byte[] encrypted = input.readNBytes(length);
        assertEquals(length, encrypted.length); assertEquals(-1, input.read());
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(client.secret, "AES"), new GCMParameterSpec(128, encrypted, 0, 12));
        return cipher.doFinal(encrypted, 12, encrypted.length - 12);
    }
    private byte[] awaitPacket(Client client, int type) throws Exception {
        long deadline = System.nanoTime() + WAIT;
        while (System.nanoTime() < deadline) {
            try {
                byte[] plain = receive(client);
                if (Byte.toUnsignedInt(plain[0]) == type) return plain;
                if (plain[0] == 8) send(client, plain);
            } catch (SocketTimeoutException | javax.crypto.AEADBadTagException ignored) { }
        }
        throw new AssertionError("No UDP packet type " + type);
    }
    private void assertNoSound(Client client) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(180);
        while (System.nanoTime() < deadline) {
            try {
                byte[] plain = receive(client);
                assertNotEquals(2, Byte.toUnsignedInt(plain[0]), "Unexpected or duplicate sound packet");
                if (plain[0] == 8) send(client, plain);
            } catch (SocketTimeoutException ignored) { }
        }
    }
    private static void assertNoDelivery(Peer peer) throws Exception { assertNull(peer.deliveries.poll(180, TimeUnit.MILLISECONDS)); }
    private static LiveVoiceHub.Delivery take(Peer peer) throws Exception {
        var delivery = peer.deliveries.poll(3, TimeUnit.SECONDS); assertNotNull(delivery, "No hub audio delivery"); return delivery;
    }
    private void assertNoSecret() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(180);
        while (System.nanoTime() < deadline) {
            var message = tcp.poll(30, TimeUnit.MILLISECONDS);
            if (message != null) assertNotEquals("voicechat:secret", message.channel(), "Stale game session obtained a secret");
        }
    }
    private void relay(Peer peer, long sequence, byte[] opus) {
        hub.send(peer.owner, new LiveVoiceFrame(peer.session.playerId(), peer.session.sessionId(), sequence, 32, opus));
    }
    private static Sound readSound(byte[] plain) throws Exception {
        var input = reader(plain); assertEquals(2, input.readUnsignedByte());
        UUID source = uuid(input), player = uuid(input); byte[] opus = input.readNBytes(readLength(input));
        long sequence = input.readLong(); float distance = input.readFloat(); int flags = input.readUnsignedByte();
        assertEquals(-1, input.read()); return new Sound(source, player, opus, sequence, distance, flags);
    }
    private static byte[] opus() throws Exception {
        var encoder = new OpusEncoder(48000, 1, OpusApplication.OPUS_APPLICATION_VOIP);
        short[] pcm = new short[960];
        for (int i = 0; i < pcm.length; i++) pcm[i] = (short) (1200 * Math.sin(2 * Math.PI * 375 * i / 48000));
        byte[] bytes = new byte[1275]; int length = encoder.encode(pcm, 0, pcm.length, bytes, 0, bytes.length);
        return Arrays.copyOf(bytes, length);
    }
    private static LiveVoiceSession at(LiveVoiceSession p, String world, double x) {
        return new LiveVoiceSession(p.playerId(), p.sessionId(), world, x, p.y(), p.z(), p.canSend(), p.canReceive(), p.muted(), p.deafened());
    }
    private static LiveVoiceSession flags(LiveVoiceSession p, boolean send, boolean receive, boolean mute, boolean deafen) {
        return new LiveVoiceSession(p.playerId(), p.sessionId(), p.world(), p.x(), p.y(), p.z(), send, receive, mute, deafen);
    }
    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + WAIT;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
        assertTrue(condition.getAsBoolean(), "Timed out waiting for server state");
    }
    private static DataInputStream reader(byte[] bytes) { return new DataInputStream(new ByteArrayInputStream(bytes)); }
    private static UUID uuid(DataInputStream input) throws Exception { return new UUID(input.readLong(), input.readLong()); }
    private static void uuid(DataOutputStream output, UUID id) throws Exception { output.writeLong(id.getMostSignificantBits()); output.writeLong(id.getLeastSignificantBits()); }
    private static void writeLength(DataOutputStream output, int length) throws Exception {
        while (length >= 128) { output.writeByte((length & 127) | 128); length >>>= 7; } output.writeByte(length);
    }
    private static int readLength(DataInputStream input) throws Exception {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) { int part = input.readUnsignedByte(); value |= (part & 127) << shift; if ((part & 128) == 0) return value; }
        throw new EOFException("Invalid wire length");
    }
    private static final class Client {
        LiveVoiceSession session; final DatagramSocket socket; byte[] secret;
        Client(LiveVoiceSession session, DatagramSocket socket) { this.session = session; this.socket = socket; }
    }
    private static final class Peer {
        final Object owner = new Object(); final UUID source = UUID.randomUUID();
        final LinkedBlockingQueue<LiveVoiceHub.Delivery> deliveries = new LinkedBlockingQueue<>();
        LiveVoiceSession session;
        Peer(LiveVoiceSession session) { this.session = session; }
    }
    private record Sound(UUID source, UUID player, byte[] opus, long sequence, float distance, int flags) { }
}
