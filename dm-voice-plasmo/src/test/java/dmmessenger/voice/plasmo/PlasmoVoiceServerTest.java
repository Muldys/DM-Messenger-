package dmmessenger.voice.plasmo;

import com.google.common.io.ByteStreams;
import dmmessenger.config.LiveVoiceOptions;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.LiveVoiceFrame;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.call.VoiceConversation;
import dmmessenger.voice.group.VoiceGroupControl;
import su.plo.voice.proto.data.audio.source.DirectSourceInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.packets.Packet;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.tcp.PacketTcpCodec;
import su.plo.voice.proto.packets.tcp.clientbound.*;
import su.plo.voice.proto.packets.tcp.serverbound.*;
import su.plo.voice.proto.packets.udp.PacketUdp;
import su.plo.voice.proto.packets.udp.PacketUdpCodec;
import su.plo.voice.proto.packets.udp.bothbound.PingPacket;
import su.plo.voice.proto.packets.udp.clientbound.SourceAudioPacket;
import su.plo.voice.proto.packets.udp.serverbound.PlayerAudioPacket;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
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
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** Real loopback datagrams and published protocol codecs; no microphone/playback claim. */
@Timeout(15)
class PlasmoVoiceServerTest {
    private static final byte[] OPUS_TEST_BYTES = {0x78, 0x12, 0x23, 0x34, 0x45};
    private static final long WAIT_NANOS = TimeUnit.SECONDS.toNanos(3);
    private final UUID serverId = UUID.randomUUID();
    private final LinkedBlockingQueue<PlasmoVoiceServer.Outbound> outbound = new LinkedBlockingQueue<>();
    private final List<PlasmoVoiceServer.Outbound> pending = new ArrayList<>();
    private final Map<UUID, PlasmoVoiceServer.Player> players = new LinkedHashMap<>();
    private final List<Client> clients = new ArrayList<>();
    private final List<String> logs = new java.util.concurrent.CopyOnWriteArrayList<>();
    private PlasmoVoiceServer server;
    private final LiveVoiceHub hub = new LiveVoiceHub(32, true);
    private InetSocketAddress endpoint;

    @BeforeEach void startServer() throws Exception {
        int port;
        try (var reservation = new DatagramSocket(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0))) {
            port = reservation.getLocalPort();
        }
        var options = new LiveVoiceOptions(true, "127.0.0.1", port, "127.0.0.1", 0,
                32, 1024, 250, 30);
        endpoint = new InetSocketAddress("127.0.0.1", port);
        server = new PlasmoVoiceServer(options, serverId, outbound::offer, logs::add, hub);
    }

    @AfterEach void closeServer() {
        if (server != null) server.close();
        for (Client client : clients) client.socket.close();
        if (server != null) assertEquals(0, server.connectedPlayers());
        assertTrue(logs.stream().noneMatch(log -> log.contains("internal error")), logs.toString());
    }

    @Test void bootstrapAndBidirectionalRelayUseRecipientTokensAndWrappedSharedAudioKey() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);
        await(() -> server.connectedPlayers() == 2);
        assertArrayEquals(alice.audioKey.getEncoded(), bob.audioKey.getEncoded());
        assertNotEquals(alice.secret, bob.secret);
        assertEquals(serverId, bob.config.getServerId());
        assertEquals(48_000, bob.config.getCaptureInfo().getSampleRate());

        sendAudio(alice, 1, 16, OPUS_TEST_BYTES);
        PacketUdp envelope = receiveAudio(bob);
        assertEquals(bob.secret, envelope.getSecret());
        assertNotEquals(alice.secret, envelope.getSecret());
        SourceAudioPacket received = (SourceAudioPacket) envelope.getPacketUntyped();
        assertEquals(1, received.getSequenceNumber());
        assertEquals(16, received.getDistance());
        assertArrayEquals(OPUS_TEST_BYTES, decrypt(bob, received.getData()));

        sendTcp(bob, new SourceInfoRequestPacket(received.getSourceId()));
        SourceInfoPacket source = awaitTcp(bob, SourceInfoPacket.class);
        assertInstanceOf(PlayerSourceInfo.class, source.getSourceInfo());
        assertEquals(received.getSourceId(), source.getSourceInfo().getId());

        sendAudio(bob, 3, 32, new byte[]{9, 8, 7});
        SourceAudioPacket reverse = (SourceAudioPacket) receiveAudio(alice).getPacketUntyped();
        assertArrayEquals(new byte[]{9, 8, 7}, decrypt(alice, reverse.getData()));
        assertNotEquals(received.getSourceId(), reverse.getSourceId());

        sendTcp(alice, new PlayerAudioEndPacket(2, PlasmoPackets.proximityActivationId(), (short) 16));
        SourceAudioEndPacket end = awaitTcp(bob, SourceAudioEndPacket.class);
        assertEquals(received.getSourceId(), end.getSourceId());
        assertEquals(2, end.getSequenceNumber());
    }

    @Test void native263ClientVersionCompletesHandshakeAndRelaysAudio() throws Exception {
        Client alice = addClient("Native263", "world", 0, 0, 0);
        Client bob = addClient("DM263", "world", 5, 0, 0);
        // Literal versions mirror PlayerInfoPacket from the official Fabric 26.3 / Plasmo 2.2.2 build.
        handshake(alice, "26.3", "2.2.2");
        handshake(bob);
        await(() -> server.connectedPlayers() == 2);
        sendAudio(alice, 1, 16, OPUS_TEST_BYTES);
        var audio = (SourceAudioPacket) receiveAudio(bob).getPacketUntyped();
        assertArrayEquals(OPUS_TEST_BYTES, decrypt(bob, audio.getData()));
    }

    @Test void otherGameAndUntestedProtocolVersionsDoNotReceiveConnectionCredentials() throws Exception {
        Client client = addClient("Unsupported", "world", 0, 0, 0);
        for (String[] versions : List.of(new String[]{"1.21.1", "2.2.2"},
                new String[]{"26.4", "2.2.2"}, new String[]{"26.3", "2.1.17"})) {
            sendTcp(client, new PlayerInfoPacket(versions[0], versions[1],
                    client.keys.getPublic().getEncoded(), false, false));
            barrier(client);
            assertNoPendingTcp(client, ConnectionPacket.class);
            assertEquals(0, server.connectedPlayers());
        }
        // A rejected attempt does not prevent a later supported handshake in the same game session.
        handshake(client, "26.3", "2.2.2");
        await(() -> server.connectedPlayers() == 1);
    }

    @Test void currentWorldRadiusAndServerPermissionsGateEveryDatagram() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);
        sendAudio(alice, 1, 32, OPUS_TEST_BYTES);
        receiveAudio(bob);

        publish(bob, at(bob.session, "nether", 5, 0, 0));
        sendAudio(alice, 2, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        publish(bob, at(bob.session, "world", 9, 0, 0));
        sendAudio(alice, 3, 8, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        publish(bob, at(bob.session, "world", 0, 33, 0));
        sendAudio(alice, 4, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);

        publish(bob, flags(at(bob.session, "world", 5, 0, 0), true, false, false, false));
        sendAudio(alice, 5, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        publish(bob, flags(bob.session, true, true, false, true));
        sendAudio(alice, 6, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        publish(bob, flags(bob.session, true, true, false, false));
        publish(alice, flags(alice.session, false, true, false, false));
        sendAudio(alice, 7, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        publish(alice, flags(alice.session, true, true, true, false));
        sendAudio(alice, 8, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        publish(alice, flags(alice.session, true, true, false, false));
        sendAudio(alice, 9, 32, OPUS_TEST_BYTES);
        assertEquals(9, ((SourceAudioPacket) receiveAudio(bob).getPacketUntyped()).getSequenceNumber());
    }

    @Test void clientMuteAndDeafenUpdatesTakeEffectWithoutGameReconnect() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);

        sendTcp(alice, new PlayerStatePacket(false, true));
        barrier(alice);
        sendAudio(alice, 1, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        sendTcp(alice, new PlayerStatePacket(false, false));
        sendTcp(bob, new PlayerStatePacket(true, false));
        barrier(bob);
        sendAudio(alice, 2, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
        sendTcp(bob, new PlayerStatePacket(false, false));
        barrier(bob);
        sendAudio(alice, 3, 32, OPUS_TEST_BYTES);
        assertEquals(3, ((SourceAudioPacket) receiveAudio(bob).getPacketUntyped()).getSequenceNumber());
    }

    @Test void renewedHandshakeInvalidatesOldTokenAndChangesSourceIdentity() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);
        sendAudio(alice, 10, 32, OPUS_TEST_BYTES);
        UUID oldSource = ((SourceAudioPacket) receiveAudio(bob).getPacketUntyped()).getSourceId();
        UUID oldToken = alice.secret;
        handshake(alice);
        assertNotEquals(oldToken, alice.secret);
        send(alice, new PlayerAudioPacket(99, encrypt(alice, OPUS_TEST_BYTES),
                PlasmoPackets.proximityActivationId(), (short) 32, false), oldToken);
        assertNoAudio(bob);
        sendAudio(alice, 0, 32, OPUS_TEST_BYTES);
        SourceAudioPacket fresh = (SourceAudioPacket) receiveAudio(bob).getPacketUntyped();
        assertNotEquals(oldSource, fresh.getSourceId());
        assertEquals(0, fresh.getSequenceNumber());
        assertArrayEquals(OPUS_TEST_BYTES, decrypt(bob, fresh.getData()));
    }

    @Test void gameReconnectRejectsOldGameSessionAndUdpToken() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);
        sendAudio(alice, 1, 32, OPUS_TEST_BYTES);
        receiveAudio(bob);
        LiveVoiceSession oldSession = alice.session;
        UUID oldToken = alice.secret;
        publish(alice, new LiveVoiceSession(oldSession.playerId(), UUID.randomUUID(), "world",
                0, 0, 0, true, true, false, false));
        send(alice, new PlayerAudioPacket(100, encrypt(alice, OPUS_TEST_BYTES),
                PlasmoPackets.proximityActivationId(), (short) 32, false), oldToken);
        assertNoAudio(bob);
        assertTrue(server.receiveTcp(oldSession.playerId(), oldSession.sessionId(),
                PacketTcpCodec.encode(new PlayerStatePacket(false, false))));
        handshake(alice);
        sendAudio(alice, 0, 32, OPUS_TEST_BYTES);
        assertEquals(0, ((SourceAudioPacket) receiveAudio(bob).getPacketUntyped()).getSequenceNumber());
        players.remove(alice.session.playerId());
        server.publishPlayers(players.values());
        await(() -> server.connectedPlayers() == 1);
        sendAudio(alice, 1, 32, OPUS_TEST_BYTES);
        assertNoAudio(bob);
    }

    @Test void malformedPacketsAndInvalidActivationDoNotKillHealthyRelay() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);
        sendAudio(alice, 1, 32, OPUS_TEST_BYTES);
        receiveAudio(bob);
        long droppedBefore = server.droppedPackets();
        sendRaw(alice, new byte[]{0});
        sendRaw(alice, new byte[1025]);
        send(alice, new PlayerAudioPacket(2, new byte[31], PlasmoPackets.proximityActivationId(), (short) 32, false), alice.secret);
        assertFalse(server.receiveTcp(alice.session.playerId(), alice.session.sessionId(), new byte[4097]));
        assertTrue(server.receiveTcp(alice.session.playerId(), alice.session.sessionId(), new byte[]{10}));
        send(alice, new PlayerAudioPacket(3, encrypt(alice, OPUS_TEST_BYTES), UUID.randomUUID(), (short) 32, false), alice.secret);
        send(alice, new PlayerAudioPacket(4, encrypt(alice, OPUS_TEST_BYTES), PlasmoPackets.proximityActivationId(), (short) 33, false), alice.secret);
        send(alice, new PlayerAudioPacket(5, encrypt(alice, OPUS_TEST_BYTES), PlasmoPackets.proximityActivationId(), (short) 32, true), alice.secret);
        assertNoAudio(bob);
        await(() -> server.droppedPackets() > droppedBefore);
        sendAudio(alice, 6, 32, OPUS_TEST_BYTES);
        SourceAudioPacket healthy = (SourceAudioPacket) receiveAudio(bob).getPacketUntyped();
        assertArrayEquals(OPUS_TEST_BYTES, decrypt(bob, healthy.getData()));
        assertEquals(2, server.connectedPlayers());
    }

    @Test void duplicateAudioSequenceAndForeignEndpointCannotInjectFrames() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 5, 0, 0);
        handshake(alice);
        handshake(bob);
        sendAudio(alice, 5, 32, OPUS_TEST_BYTES);
        receiveAudio(bob);
        sendAudio(alice, 5, 32, OPUS_TEST_BYTES);
        sendAudio(alice, 4, 32, OPUS_TEST_BYTES);
        send(bob, new PlayerAudioPacket(10, encrypt(alice, OPUS_TEST_BYTES),
                PlasmoPackets.proximityActivationId(), (short) 32, false), alice.secret);
        assertNoAudio(bob);
        sendAudio(alice, 6, 32, OPUS_TEST_BYTES);
        assertEquals(6, ((SourceAudioPacket) receiveAudio(bob).getPacketUntyped()).getSequenceNumber());
    }

    @Test void endMarkerRespectsRequestedDistanceAndInvalidEndDoesNotAdvanceSequence() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client near = addClient("Near", "world", 5, 0, 0);
        Client far = addClient("Far", "world", 20, 0, 0);
        handshake(alice);
        handshake(near);
        handshake(far);
        sendAudio(alice, 1, 8, OPUS_TEST_BYTES);
        UUID sourceId = ((SourceAudioPacket) receiveAudio(near).getPacketUntyped()).getSourceId();
        assertNoAudio(far);
        sendTcp(alice, new PlayerAudioEndPacket(2, PlasmoPackets.proximityActivationId(), (short) 8));
        assertEquals(sourceId, awaitTcp(near, SourceAudioEndPacket.class).getSourceId());
        barrier(far);
        assertNoPendingTcp(far, SourceAudioEndPacket.class);

        sendTcp(alice, new PlayerAudioEndPacket(3, PlasmoPackets.proximityActivationId(), (short) 0));
        barrier(alice);
        sendAudio(alice, 3, 8, OPUS_TEST_BYTES);
        assertEquals(3, ((SourceAudioPacket) receiveAudio(near).getPacketUntyped()).getSequenceNumber());
    }

    @Test void foreignTransportSharesAudienceAudioSourceMetadataAndEndWithoutDoublePlayback() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client external = addClient("Simple", "world", 5, 0, 0);
        handshake(alice);
        Object externalOwner = new Object();
        UUID externalSource = UUID.randomUUID();
        var foreignFrames = new LinkedBlockingQueue<LiveVoiceHub.Delivery>();
        hub.register(externalOwner, external.session, external.name, externalSource, foreignFrames::offer);

        sendAudio(alice, 1, 32, OPUS_TEST_BYTES);
        var fromPlasmo = foreignFrames.poll(3, TimeUnit.SECONDS);
        assertNotNull(fromPlasmo);
        assertTrue(hub.canDeliver(externalOwner, fromPlasmo));
        assertArrayEquals(OPUS_TEST_BYTES, fromPlasmo.frame().opus());
        assertEquals(alice.session.playerId(), fromPlasmo.source().session().playerId());
        assertNull(foreignFrames.poll(50, TimeUnit.MILLISECONDS));

        hub.send(externalOwner, new LiveVoiceFrame(external.session.playerId(), external.session.sessionId(),
                7, 32, OPUS_TEST_BYTES));
        var received = (SourceAudioPacket) receiveAudio(alice).getPacketUntyped();
        assertEquals(externalSource, received.getSourceId());
        assertArrayEquals(OPUS_TEST_BYTES, decrypt(alice, received.getData()));
        assertNoAudio(alice);
        sendTcp(alice, new SourceInfoRequestPacket(externalSource));
        var metadata = awaitTcp(alice, SourceInfoPacket.class,
                source -> source.getSourceInfo().getId().equals(externalSource));
        assertInstanceOf(PlayerSourceInfo.class, metadata.getSourceInfo());

        hub.send(externalOwner, LiveVoiceFrame.end(external.session.playerId(), external.session.sessionId(), 8, 32));
        assertEquals(externalSource, awaitTcp(alice, SourceAudioEndPacket.class).getSourceId());
        hub.update(externalOwner, flags(external.session, false, true, true, false));
        hub.send(externalOwner, new LiveVoiceFrame(external.session.playerId(), external.session.sessionId(),
                9, 32, OPUS_TEST_BYTES));
        assertNoAudio(alice);
    }

    @Test void privateCallRequiresItsActivationAndNeverLeaksDelayedPrivateInputToProximity() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "nether", 1000, 0, 0);
        Client outsider = addClient("Outsider", "world", 1, 0, 0);
        for (Client client : List.of(alice, bob, outsider)) handshake(client);
        byte[] opus = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe}; // valid mono 48 kHz / 20 ms silence

        sendAudio(alice, 1, 32, opus);
        receiveAudio(outsider); assertNoAudio(bob);
        UUID call = UUID.randomUUID();
        hub.publishConversations(List.of(conversation(call, VoiceConversation.Kind.PRIVATE, 0, alice, bob)));
        UUID epoch = hub.audioScope(call); assertNotNull(epoch);
        assertEquals(epoch, hub.audioScopeForPlayer(alice.session.playerId(), alice.session.sessionId()));
        sendAudio(alice, 2, 32, opus); // captured before acceptance: still tagged proximity
        assertNoAudio(bob); assertNoAudio(outsider);

        sendScopedAudio(alice, 3, epoch, opus);
        SourceAudioPacket privateAudio = (SourceAudioPacket) receiveAudio(bob).getPacketUntyped();
        assertArrayEquals(opus, decrypt(bob, privateAudio.getData()));
        PlayerSourceInfo source = (PlayerSourceInfo) awaitTcp(bob, SourceInfoPacket.class,
                value -> value.getSourceInfo().getId().equals(privateAudio.getSourceId())).getSourceInfo();
        assertEquals(epoch, source.getLineId()); assertNoAudio(outsider);
        sendTcp(bob, new SourceInfoRequestPacket(privateAudio.getSourceId()));
        assertEquals(epoch, ((PlayerSourceInfo) awaitTcp(bob, SourceInfoPacket.class).getSourceInfo()).getLineId());

        sendScopedAudio(bob, 1, epoch, opus);
        assertArrayEquals(opus, decrypt(alice, ((SourceAudioPacket) receiveAudio(alice).getPacketUntyped()).getData()));
        sendTcp(alice, new PlayerAudioEndPacket(4, epoch, (short) 32));
        assertEquals(privateAudio.getSourceId(), awaitTcp(bob, SourceAudioEndPacket.class).getSourceId());

        hub.publishConversations(List.of());
        publish(bob, at(bob.session, "world", 5, 0, 0));
        sendScopedAudio(alice, 5, epoch, opus); // delayed private capture must NOT be reclassified public
        assertNoAudio(bob); assertNoAudio(outsider);
        sendTcp(alice, new PlayerAudioEndPacket(6, epoch, (short) 32));
        barrier(alice); assertNoPendingTcp(bob, SourceAudioEndPacket.class); assertNoPendingTcp(outsider, SourceAudioEndPacket.class);
        sendTcp(bob, new SourceInfoRequestPacket(privateAudio.getSourceId()));
        barrier(bob); assertNoPendingTcp(bob, SourceInfoPacket.class);
        sendAudio(alice, 7, 32, opus);
        assertEquals(7, ((SourceAudioPacket) receiveAudio(bob).getPacketUntyped()).getSequenceNumber());
        assertEquals(7, ((SourceAudioPacket) receiveAudio(outsider).getPacketUntyped()).getSequenceNumber());
    }

    @Test void groupMembershipChangeRotatesWireEpochAndRejectsOldActivationAndSourceMetadata() throws Exception {
        Client alice = addClient("Alice", "world", 0, 0, 0);
        Client bob = addClient("Bob", "world", 1000, 0, 0);
        Client outsider = addClient("Outsider", "world", 1, 0, 0);
        for (Client client : List.of(alice, bob, outsider)) handshake(client);
        UUID room = UUID.randomUUID();
        hub.publishConversations(List.of(conversation(room, VoiceConversation.Kind.GROUP, 17, alice, bob)));
        UUID originalEpoch = hub.audioScope(room);
        byte[] opus = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe};
        sendScopedAudio(alice, 1, originalEpoch, opus);
        SourceAudioPacket original = (SourceAudioPacket) receiveAudio(bob).getPacketUntyped();
        awaitTcp(bob, SourceInfoPacket.class, value -> value.getSourceInfo().getId().equals(original.getSourceId()));
        hub.publishConversations(List.of(conversation(room, VoiceConversation.Kind.GROUP, 17, alice)));
        UUID aloneEpoch = hub.audioScope(room);
        hub.publishConversations(List.of(conversation(room, VoiceConversation.Kind.GROUP, 17, alice, bob)));
        UUID currentEpoch = hub.audioScope(room);
        assertNotEquals(originalEpoch, aloneEpoch); assertNotEquals(originalEpoch, currentEpoch);
        sendScopedAudio(alice, 2, originalEpoch, opus);
        assertNoAudio(bob); assertNoAudio(outsider);
        sendScopedAudio(alice, 3, currentEpoch, opus);
        SourceAudioPacket fresh = (SourceAudioPacket) receiveAudio(bob).getPacketUntyped();
        assertNotEquals(original.getSourceId(), fresh.getSourceId());
        assertEquals(currentEpoch, ((PlayerSourceInfo) awaitTcp(bob, SourceInfoPacket.class,
                value -> value.getSourceInfo().getId().equals(fresh.getSourceId())).getSourceInfo()).getLineId());
        sendTcp(bob, new SourceInfoRequestPacket(original.getSourceId()));
        barrier(bob); assertNoPendingTcp(bob, SourceInfoPacket.class);
        assertNoAudio(outsider);
    }

    @Test void nativeGroupsWithoutGuiKeepBindingsAndRekeyBeforeCrossWorldAudioAndLeaving() throws Exception {
        Client nativeClient = addClient("Native", "world", 0, 0, 0);
        Client dm = addClient("DM", "nether", 1000, 0, 0);
        Client nearby = addClient("Nearby", "world", 1, 0, 0);
        for (Client client : List.of(nativeClient, dm, nearby)) handshake(client);
        UUID group = UUID.randomUUID();
        var catalog = List.of(new VoiceGroupControl.Group(group, "Shared", false,
                nativeClient.session.playerId(), nativeClient.name, List.of()));
        server.publishGroups(nativeClient.session.playerId(), nativeClient.session.sessionId(),
                new VoiceGroupControl.Snapshot(catalog, null, null, ""));
        assertEquals(PlasmoPackets.groupActivationId(null), awaitTcp(nativeClient, ActivationRegisterPacket.class).getActivation().getId());
        UUID oldToken = nativeClient.secret;
        hub.publishConversations(List.of(conversation(group, VoiceConversation.Kind.GROUP, 17, nativeClient, dm)));
        UUID epoch = hub.audioScope(group);
        server.publishGroups(nativeClient.session.playerId(), nativeClient.session.sessionId(),
                new VoiceGroupControl.Snapshot(catalog, group, epoch, ""));
        ConnectionPacket renewed = awaitTcp(nativeClient, ConnectionPacket.class);
        assertNotEquals(oldToken, renewed.getSecret());
        assertTrue(server.connectedSession(nativeClient.session.playerId(), nativeClient.session.sessionId()));
        byte[] opus = {(byte)0xf8, (byte)0xff, (byte)0xfe};
        send(nativeClient, new PlayerAudioPacket(10, encrypt(nativeClient, opus), PlasmoPackets.groupActivationId(null), (short)32, false), oldToken);
        assertNoAudio(dm);
        nativeClient.secret = renewed.getSecret();
        send(nativeClient, new PingPacket(), nativeClient.secret);
        awaitTcp(nativeClient, ConfigPacket.class);
        assertEquals(PlasmoPackets.groupActivationId(null), awaitTcp(nativeClient, ActivationRegisterPacket.class).getActivation().getId());
        assertNotNull(receive(nativeClient, value -> value instanceof PingPacket, WAIT_NANOS));
        sendScopedAudio(nativeClient, 11, PlasmoPackets.groupActivationId(null), opus);
        assertArrayEquals(opus, decrypt(dm, ((SourceAudioPacket)receiveAudio(dm).getPacketUntyped()).getData()));
        sendScopedAudio(dm, 1, epoch, opus);
        var nativeAudio = (SourceAudioPacket)receiveAudio(nativeClient).getPacketUntyped();
        assertArrayEquals(opus, decrypt(nativeClient, nativeAudio.getData()));
        var source = awaitTcp(nativeClient, SourceInfoPacket.class, value -> value.getSourceInfo().getId().equals(nativeAudio.getSourceId()));
        assertInstanceOf(DirectSourceInfo.class, source.getSourceInfo());
        assertNoAudio(nearby);
        UUID groupToken = nativeClient.secret;
        hub.publishConversations(List.of());
        server.publishGroups(nativeClient.session.playerId(), nativeClient.session.sessionId(),
                new VoiceGroupControl.Snapshot(catalog, null, null, ""));
        var left = awaitTcp(nativeClient, ConnectionPacket.class);
        assertNotEquals(groupToken, left.getSecret());
        send(nativeClient, new PlayerAudioPacket(12, encrypt(nativeClient, opus), PlasmoPackets.groupActivationId(null), (short)32, false), groupToken);
        assertNoAudio(nearby);
    }

    @Test void talkingAtFiftyFramesPerSecondDoesNotConsumeTheGroupsGuiBudget() throws Exception {
        Client client = addClient("Talking", "world", 0, 0, 0);
        Client listener = addClient("Peer", "world", 1, 0, 0);
        handshake(client);
        var frames = new java.util.concurrent.atomic.AtomicInteger();
        hub.register(new Object(), listener.session, listener.name, UUID.randomUUID(), delivery -> frames.incrementAndGet());
        for (int i = 1; i <= 50; i++) sendAudio(client, i, 32, OPUS_TEST_BYTES);
        await(() -> frames.get() == 50);
        var requests = new LinkedBlockingQueue<VoiceGroupControl.Request>();
        server.setGroupRequests(requests::offer);
        assertTrue(server.receiveGroupTcp(client.session.playerId(), client.session.sessionId(), PlasmoVoiceServer.GROUP_CHANNEL,
                PvGroupsCodec.envelope("browse", "while-speaking", Map.of())));
        var request = requests.poll(3, TimeUnit.SECONDS);
        assertNotNull(request); assertEquals("while-speaking", request.requestId());
    }

    @Test void guiJoinAcknowledgementPrecedesUdpReconnectThatClosesNativePendingChannels() throws Exception {
        Client client = addClient("GUI", "world", 0, 0, 0);
        handshake(client);
        var requests = new LinkedBlockingQueue<VoiceGroupControl.Request>();
        server.setGroupRequests(requests::offer);
        UUID group = UUID.randomUUID();
        var catalog = List.of(new VoiceGroupControl.Group(group, "GUI", false, client.session.playerId(), client.name, List.of()));
        server.publishGroups(client.session.playerId(), client.session.sessionId(), new VoiceGroupControl.Snapshot(catalog, null, null, ""));
        barrier(client);
        assertTrue(server.receiveGroupTcp(client.session.playerId(), client.session.sessionId(), PlasmoVoiceServer.GROUP_CHANNEL,
                PvGroupsCodec.envelope("handshake", "hello", Map.of("protocolVersion", 1, "minProtocolVersion", 1))));
        assertTrue(server.receiveGroupTcp(client.session.playerId(), client.session.sessionId(), PlasmoVoiceServer.GROUP_CHANNEL,
                PvGroupsCodec.envelope("join", "join-request", Map.of("groupId", PvGroupsCodec.uuid(group)))));
        var request = requests.poll(3, TimeUnit.SECONDS); assertNotNull(request);
        assertEquals("join-request", request.requestId());
        outbound.clear(); pending.clear();
        hub.publishConversations(List.of(conversation(group, VoiceConversation.Kind.GROUP, 17, client)));
        server.publishGroups(client.session.playerId(), client.session.sessionId(),
                new VoiceGroupControl.Snapshot(catalog, group, hub.audioScope(group), "OK", request.requestId()));
        var first = outbound.poll(3, TimeUnit.SECONDS); assertNotNull(first);
        assertEquals(PlasmoVoiceServer.GROUP_CHANNEL, first.channel());
        var envelope = PvGroupsCodec.map(PvGroupsCodec.read(first.payload()));
        assertEquals("join-request", envelope.get("requestId")); assertEquals("join_result", envelope.get("type"));
        assertArrayEquals(PvGroupsCodec.result("success"), (byte[])envelope.get("payload"));
        var second = outbound.poll(3, TimeUnit.SECONDS); assertNotNull(second);
        assertEquals(PlasmoPackets.CHANNEL, second.channel());
        assertInstanceOf(ConnectionPacket.class, PacketTcpCodec.decode(ByteStreams.newDataInput(second.payload()), PacketDirection.CLIENT).orElseThrow());
    }

    private static VoiceConversation conversation(UUID id, VoiceConversation.Kind kind, long group, Client... clients) {
        Map<UUID, VoiceConversation.Participant> members = new LinkedHashMap<>();
        for (Client client : clients) members.put(client.session.playerId(), new VoiceConversation.Participant(
                client.session.playerId(), client.session.sessionId(), true, true));
        return new VoiceConversation(id, kind, group, members);
    }

    private void sendScopedAudio(Client client, long sequence, UUID activation, byte[] opus) throws Exception {
        send(client, new PlayerAudioPacket(sequence, encrypt(client, opus), activation, (short) 32, false), client.secret);
    }

    private Client addClient(String name, String world, double x, double y, double z) throws Exception {
        var session = new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), world, x, y, z,
                true, true, false, false);
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var client = new Client(name, session, generator.generateKeyPair());
        clients.add(client);
        publish(client, session);
        return client;
    }

    private void publish(Client client, LiveVoiceSession state) {
        client.session = state;
        players.put(state.playerId(), new PlasmoVoiceServer.Player(state, client.name));
        server.publishPlayers(players.values());
    }

    private void handshake(Client client) throws Exception {
        handshake(client, PlasmoPackets.MINECRAFT_VERSION, PlasmoPackets.CLIENT_VERSION);
    }

    private void handshake(Client client, String minecraftVersion, String voiceVersion) throws Exception {
        assertTrue(server.requestPlayerInfo(client.session.playerId(), client.session.sessionId()));
        if (client.secret == null) awaitTcp(client, PlayerInfoRequestPacket.class);
        // A re-handshake can be client initiated while the server's info-request retry is throttled.
        sendTcp(client, new PlayerInfoPacket(minecraftVersion, voiceVersion,
                client.keys.getPublic().getEncoded(), false, false));
        ConnectionPacket connection = awaitTcp(client, ConnectionPacket.class);
        client.secret = connection.getSecret();
        assertEquals(endpoint.getPort(), connection.getPort());
        send(client, new PingPacket(), client.secret);
        client.config = awaitTcp(client, ConfigPacket.class);
        assertNotNull(client.config.getEncryption());
        assertEquals("AES/CBC/PKCS5Padding", client.config.getEncryption().getAlgorithm());
        var unwrap = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        unwrap.init(Cipher.DECRYPT_MODE, client.keys.getPrivate());
        client.audioKey = new SecretKeySpec(unwrap.doFinal(client.config.getEncryption().getData()), "AES");
        // Consuming the server's acknowledgement also establishes ordering for later negative checks.
        PacketUdp ping = receive(client, packet -> packet instanceof PingPacket, WAIT_NANOS);
        assertNotNull(ping);
        assertEquals(client.secret, ping.getSecret());
    }

    private void sendTcp(Client client, Packet<?> packet) {
        byte[] encoded = PacketTcpCodec.encode(packet);
        assertNotNull(encoded);
        assertTrue(server.receiveTcp(client.session.playerId(), client.session.sessionId(), encoded));
    }

    private <T extends Packet<?>> T awaitTcp(Client client, Class<T> type) throws Exception {
        return awaitTcp(client, type, packet -> true);
    }

    private <T extends Packet<?>> T awaitTcp(Client client, Class<T> type, Predicate<T> filter) throws Exception {
        long deadline = System.nanoTime() + WAIT_NANOS;
        while (System.nanoTime() < deadline) {
            for (int i = 0; i < pending.size(); i++) {
                var candidate = pending.get(i);
                if (!candidate.playerId().equals(client.session.playerId())
                        || !candidate.sessionId().equals(client.session.sessionId())) continue;
                Packet<?> packet = PacketTcpCodec.decode(ByteStreams.newDataInput(candidate.payload()),
                        PacketDirection.CLIENT).orElseThrow();
                if (type.isInstance(packet) && filter.test(type.cast(packet))) {
                    pending.remove(i);
                    return type.cast(packet);
                }
            }
            var next = outbound.poll(20, TimeUnit.MILLISECONDS);
            if (next != null) pending.add(next);
        }
        fail("No " + type.getSimpleName() + " for " + client.name + "; logs=" + logs);
        return null;
    }

    private void barrier(Client client) throws Exception {
        String marker = UUID.randomUUID().toString().substring(0, 16);
        sendTcp(client, new LanguageRequestPacket(marker));
        awaitTcp(client, LanguagePacket.class, language -> language.getLanguageName().equals(marker));
    }

    private void assertNoPendingTcp(Client client, Class<? extends Packet<?>> type) throws Exception {
        outbound.drainTo(pending);
        for (var candidate : pending) {
            if (!candidate.playerId().equals(client.session.playerId())
                    || !candidate.sessionId().equals(client.session.sessionId())) continue;
            Packet<?> packet = PacketTcpCodec.decode(ByteStreams.newDataInput(candidate.payload()),
                    PacketDirection.CLIENT).orElseThrow();
            assertFalse(type.isInstance(packet), "Unexpected " + type.getSimpleName() + " for " + client.name);
        }
    }

    private void sendAudio(Client client, long sequence, int distance, byte[] opus) throws Exception {
        send(client, new PlayerAudioPacket(sequence, encrypt(client, opus),
                PlasmoPackets.proximityActivationId(), (short) distance, false), client.secret);
    }

    private void send(Client client, Packet<?> packet, UUID secret) throws Exception {
        sendRaw(client, PacketUdpCodec.encodeThrowing(packet, secret));
    }

    private void sendRaw(Client client, byte[] bytes) throws Exception {
        client.socket.send(new DatagramPacket(bytes, bytes.length, endpoint));
    }

    private PacketUdp receiveAudio(Client client) throws Exception {
        var packet = receive(client, value -> value instanceof SourceAudioPacket, WAIT_NANOS);
        assertNotNull(packet, "No audio for " + client.name + "; logs=" + logs);
        return packet;
    }

    private void assertNoAudio(Client client) throws Exception {
        assertNull(receive(client, packet -> packet instanceof SourceAudioPacket,
                TimeUnit.MILLISECONDS.toNanos(200)), "Unexpected audio for " + client.name);
    }

    private PacketUdp receive(Client client, Predicate<Packet<?>> filter, long waitNanos) throws Exception {
        long deadline = System.nanoTime() + waitNanos;
        while (System.nanoTime() < deadline) {
            var datagram = new DatagramPacket(new byte[2048], 2048);
            try {
                client.socket.receive(datagram);
            } catch (SocketTimeoutException ignored) {
                continue;
            }
            assertEquals(endpoint, datagram.getSocketAddress());
            PacketUdp packet = PacketUdpCodec.decodeThrowing(ByteStreams.newDataInput(
                    Arrays.copyOf(datagram.getData(), datagram.getLength())), PacketDirection.CLIENT);
            if (filter.test(packet.getPacketUntyped())) return packet;
        }
        return null;
    }

    private static byte[] encrypt(Client client, byte[] opus) throws Exception {
        byte[] iv = new byte[16];
        new SecureRandom().nextBytes(iv);
        var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.ENCRYPT_MODE, client.audioKey, new IvParameterSpec(iv));
        byte[] encrypted = cipher.doFinal(opus);
        byte[] result = Arrays.copyOf(iv, iv.length + encrypted.length);
        System.arraycopy(encrypted, 0, result, iv.length, encrypted.length);
        return result;
    }

    private static byte[] decrypt(Client client, byte[] data) throws Exception {
        var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, client.audioKey, new IvParameterSpec(data, 0, 16));
        return cipher.doFinal(data, 16, data.length - 16);
    }

    private static LiveVoiceSession at(LiveVoiceSession state, String world, double x, double y, double z) {
        return new LiveVoiceSession(state.playerId(), state.sessionId(), world, x, y, z,
                state.canSend(), state.canReceive(), state.muted(), state.deafened());
    }

    private static LiveVoiceSession flags(LiveVoiceSession state, boolean send, boolean receive,
                                          boolean muted, boolean deafened) {
        return new LiveVoiceSession(state.playerId(), state.sessionId(), state.world(), state.x(), state.y(), state.z(),
                send, receive, muted, deafened);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + WAIT_NANOS;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) LockSupport.parkNanos(1_000_000);
        assertTrue(condition.getAsBoolean(), "Condition not reached before timeout");
    }

    private static final class Client {
        final String name;
        final KeyPair keys;
        final DatagramSocket socket;
        LiveVoiceSession session;
        UUID secret;
        ConfigPacket config;
        SecretKeySpec audioKey;

        Client(String name, LiveVoiceSession session, KeyPair keys) throws Exception {
            this.name = name;
            this.session = session;
            this.keys = keys;
            socket = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0));
            socket.setSoTimeout(25);
        }
    }
}
