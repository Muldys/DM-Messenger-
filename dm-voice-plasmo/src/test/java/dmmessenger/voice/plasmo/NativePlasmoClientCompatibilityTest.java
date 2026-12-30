package dmmessenger.voice.plasmo;

import com.google.common.io.ByteStreams;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import su.plo.voice.proto.data.audio.capture.CaptureInfo;
import su.plo.voice.proto.data.audio.capture.VoiceActivation;
import su.plo.voice.proto.data.audio.codec.CodecInfo;
import su.plo.voice.proto.data.audio.line.VoiceSourceLine;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.data.encryption.EncryptionInfo;
import su.plo.voice.proto.data.player.VoicePlayerInfo;
import su.plo.voice.proto.packets.Packet;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.tcp.PacketTcpCodec;
import su.plo.voice.proto.packets.tcp.clientbound.*;
import su.plo.voice.proto.packets.tcp.serverbound.PlayerInfoPacket;
import su.plo.voice.proto.packets.udp.PacketUdpCodec;
import su.plo.voice.proto.packets.udp.bothbound.PingPacket;
import su.plo.voice.proto.packets.udp.clientbound.SourceAudioPacket;
import su.plo.voice.proto.packets.udp.serverbound.PlayerAudioPacket;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Native 2.2.2 wire fixture, independent of DM's server/config builders. No audio devices or game processes. */
@Timeout(15)
class NativePlasmoClientCompatibilityTest {
    @Test void nativeDefaultConfigNegotiatesAndCarriesAudioBothWays() throws Exception {
        try (var nativeServer = new NativeServer()) {
            nativeServer.connect(16, 1024, true);
            byte[] opus = {(byte) 0xf8, (byte) 0xff, (byte) 0xfe};
            assertTrue(nativeServer.client.sendAudio(opus));
            PlayerAudioPacket sent = nativeServer.receive(PlayerAudioPacket.class);
            assertEquals(VoiceActivation.PROXIMITY_ID, sent.getActivationId());
            assertEquals(16, sent.getDistance());
            assertArrayEquals(opus, nativeServer.decrypt(sent.getData()));
            nativeServer.sendAudio(opus, (short) 16);
            assertArrayEquals(opus, nativeServer.frames.poll(3, TimeUnit.SECONDS).opus());
        }
    }

    @Test void nativeListenOnlyConfigAndActivationPermissionUpdatesDoNotBreakReception() throws Exception {
        try (var nativeServer = new NativeServer()) {
            nativeServer.connect(16, 1024, false);
            assertTrue(nativeServer.client.ready(), "Missing activation is not a receive ban");
            assertTrue(nativeServer.client.serverMuted());
            assertFalse(nativeServer.client.sendAudio(new byte[]{1}));
            nativeServer.sendAudio(new byte[]{2, 3}, (short) 16);
            assertNotNull(nativeServer.frames.poll(3, TimeUnit.SECONDS));
            nativeServer.tcp(new ActivationRegisterPacket(nativeServer.activation(16)));
            await(() -> !nativeServer.client.serverMuted());
            nativeServer.tcp(new ConfigPlayerInfoPacket(Map.of("pv.activation.proximity", false)));
            await(nativeServer.client::serverMuted);
            nativeServer.tcp(new ConfigPlayerInfoPacket(Map.of("pv.freecam", true)));
            nativeServer.sendAudio(new byte[]{4}, (short) 16);
            assertNotNull(nativeServer.frames.poll(3, TimeUnit.SECONDS));
            assertTrue(nativeServer.client.serverMuted(), "Unrelated permission update must not clear a denial");
            nativeServer.tcp(new ConfigPlayerInfoPacket(Map.of("pv.activation.proximity", true)));
            await(() -> !nativeServer.client.serverMuted());
            assertTrue(nativeServer.client.sendAudio(new byte[]{5}));
            assertNotNull(nativeServer.receive(PlayerAudioPacket.class));
            nativeServer.tcp(new ActivationUnregisterPacket(VoiceActivation.PROXIMITY_ID));
            await(nativeServer.client::serverMuted);
        }
    }

    @Test void nativeLargeMtuAndDistanceAreSupportedAndUnsupportedReplacementStopsSending() throws Exception {
        try (var nativeServer = new NativeServer()) {
            nativeServer.connect(256, 5000, true);
            byte[] opus = new byte[2000];
            Arrays.fill(opus, (byte) 1);
            assertTrue(nativeServer.client.sendAudio(opus));
            PlayerAudioPacket sent = nativeServer.receive(PlayerAudioPacket.class);
            assertEquals(256, sent.getDistance());
            assertArrayEquals(opus, nativeServer.decrypt(sent.getData()));
            nativeServer.sendAudio(opus, (short) 256);
            var received = nativeServer.frames.poll(3, TimeUnit.SECONDS);
            assertNotNull(received);
            assertEquals(256, received.distance());
            assertArrayEquals(opus, received.opus());
            nativeServer.tcp(nativeServer.config(256, 5000, true, "unsupported"));
            await(() -> !nativeServer.client.ready());
            assertFalse(nativeServer.client.sendAudio(new byte[]{1}));
        }
    }

    @Test void changedUnsupportedSourceMetadataInvalidatesThePreviousDecoder() throws Exception {
        try (var nativeServer = new NativeServer()) {
            nativeServer.connect(16, 1024, true);
            nativeServer.sendAudio(new byte[]{1}, (short) 16);
            assertNotNull(nativeServer.frames.poll(3, TimeUnit.SECONDS));
            nativeServer.source(true, "opus");
            nativeServer.tcp(new ConfigPlayerInfoPacket(Map.of("pv.activation.proximity", false)));
            await(nativeServer.client::serverMuted); // Worker ordering barrier after metadata replacement.
            nativeServer.frames.clear();
            nativeServer.sendAudio(new byte[]{2}, (short) 16);
            assertNull(nativeServer.frames.poll(200, TimeUnit.MILLISECONDS));
            nativeServer.source(false, "opus");
            nativeServer.tcp(new ConfigPlayerInfoPacket(Map.of("pv.activation.proximity", true)));
            await(() -> !nativeServer.client.serverMuted());
            nativeServer.sendAudio(new byte[]{3}, (short) 16);
            assertNotNull(nativeServer.frames.poll(3, TimeUnit.SECONDS));
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) LockSupport.parkNanos(1_000_000);
        assertTrue(condition.getAsBoolean(), "Timed out waiting for native transport state");
    }

    private static final class NativeServer implements AutoCloseable {
        private final DatagramSocket udp = new DatagramSocket(new InetSocketAddress("127.0.0.1", 0));
        private final UUID secret = UUID.randomUUID(), source = UUID.randomUUID();
        private final UUID player = UUID.randomUUID();
        private final byte[] key = new byte[16];
        private final LinkedBlockingQueue<byte[]> tcpPackets = new LinkedBlockingQueue<>();
        private final LinkedBlockingQueue<PlasmoVoiceClient.AudioFrame> frames = new LinkedBlockingQueue<>();
        private final PlasmoVoiceClient client = new PlasmoVoiceClient(tcpPackets::offer, frames::offer, end -> {}, log -> {});
        private SocketAddress clientAddress;
        private byte[] wrappedKey;
        private long sequence;

        NativeServer() throws Exception { udp.setSoTimeout(3000); Arrays.fill(key, (byte) 7); }

        void connect(int distance, int mtu, boolean canTalk) throws Exception {
            // Mirrors native PlayerInfoRequestScheduler/VoiceTcpServerConnectionManager, not PlasmoVoiceServer.
            tcp(new PlayerInfoRequestPacket());
            var response = PacketTcpCodec.decode(ByteStreams.newDataInput(tcpPackets.poll(4, TimeUnit.SECONDS)),
                    PacketDirection.SERVER).orElseThrow();
            var info = assertInstanceOf(PlayerInfoPacket.class, response);
            assertEquals("1.20.1", info.getMinecraftVersion());
            assertEquals("2.1.17", info.getVersion());
            var wrapper = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            wrapper.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(info.getPublicKey())));
            wrappedKey = wrapper.doFinal(key);
            // Wildcard advertisement uses Minecraft's peer host, as native default config does.
            tcp(new ConnectionPacket(secret, "0.0.0.0", udp.getLocalPort()));
            receive(PingPacket.class);
            if (distance == 16 && mtu == 1024 && canTalk) {
                // Feed the official encoder's original wire bytes directly to the DM client.
                byte[] nativeWire = nativeConfigBytes();
                String algorithm = "AES/CBC/PKCS5Padding";
                int keyOffset = new String(nativeWire, StandardCharsets.ISO_8859_1).indexOf(algorithm)
                        + algorithm.length() + Integer.BYTES;
                assertEquals(256, wrappedKey.length);
                assertArrayEquals(new byte[256], Arrays.copyOfRange(nativeWire, keyOffset, keyOffset + 256));
                System.arraycopy(wrappedKey, 0, nativeWire, keyOffset, wrappedKey.length);
                assertTrue(client.acceptTcp(nativeWire, "127.0.0.1"));
            } else tcp(config(distance, mtu, canTalk, "opus"));
            send(new PingPacket());
            await(client::ready);
            source(false, "opus");
        }

        void source(boolean stereo, String codec) {
            tcp(new SourceInfoPacket(new PlayerSourceInfo("plasmovoice", source, VoiceSourceLine.PROXIMITY_ID,
                    null, (byte) 0, new CodecInfo(codec, Map.of()), stereo, true, 0,
                    new VoicePlayerInfo(player, "NativePlayer", false, false, false))));
        }

        ConfigPacket config(int distance, int mtu, boolean canTalk, String codecName) throws Exception {
            // Encoded using the official plasmovoice-fabric-26.3-2.2.2.jar's own PacketTcpCodec,
            // SHA256 a4a399ee5a1c980f7c92f612d6f0f2b14abd48fbef7820d526961a6da868ab24.
            // Values mirror native VoiceTcpServerConnectionManager defaults. The opaque 256-byte
            // RSA field is replaced for this session; no server/key is embedded in the fixture.
            var nativeConfig = assertInstanceOf(ConfigPacket.class, PacketTcpCodec.decode(
                    ByteStreams.newDataInput(nativeConfigBytes()), PacketDirection.CLIENT).orElseThrow());
            assertEquals(48000, nativeConfig.getCaptureInfo().getSampleRate());
            assertEquals(1024, nativeConfig.getCaptureInfo().getMtuSize());
            assertEquals(List.of(8, 16, 32), nativeConfig.getActivations().iterator().next().getDistances());
            return new ConfigPacket(nativeConfig.getServerId(), new CaptureInfo(48000, mtu,
                    new CodecInfo(codecName, nativeConfig.getCaptureInfo().getEncoderInfo().getParams())),
                    new EncryptionInfo(nativeConfig.getEncryption().getAlgorithm(), wrappedKey),
                    Set.copyOf(nativeConfig.getSourceLines()), canTalk ? Set.of(activation(distance)) : Set.of(),
                    nativeConfig.getPermissions(), nativeConfig.getPlayerIconConfig());
        }

        byte[] nativeConfigBytes() throws Exception {
            try (var resource = getClass().getResourceAsStream("/plasmo-2.2.2-native-config.base64")) {
                assertNotNull(resource);
                return Base64.getMimeDecoder().decode(resource.readAllBytes());
            }
        }

        VoiceActivation activation(int distance) {
            return new VoiceActivation("proximity", "pv.activation.proximity",
                    "plasmovoice:textures/icons/microphone.png", distance == 16 ? List.of(8, 16, 32) : List.of(distance),
                    distance, true, false, true, null, 1);
        }

        void tcp(Packet<?> packet) { assertTrue(client.acceptTcp(PacketTcpCodec.encode(packet), "127.0.0.1")); }

        <T> T receive(Class<T> expected) throws Exception {
            for (int attempt = 0; attempt < 12; attempt++) {
                var datagram = new DatagramPacket(new byte[5001], 5001);
                udp.receive(datagram);
                clientAddress = datagram.getSocketAddress();
                var decoded = PlasmoUdpCodec.decodeThrowing(ByteStreams.newDataInput(
                        Arrays.copyOf(datagram.getData(), datagram.getLength())), PacketDirection.SERVER);
                assertEquals(secret, decoded.getSecret());
                var packet = decoded.getPacketUntyped();
                if (expected.isInstance(packet)) return expected.cast(packet);
            }
            throw new AssertionError("Expected native UDP packet " + expected.getSimpleName());
        }

        void send(Packet<?> packet) throws Exception {
            byte[] bytes = PlasmoUdpCodec.encodeThrowing(packet, secret);
            udp.send(new DatagramPacket(bytes, bytes.length, clientAddress));
        }

        void sendAudio(byte[] opus, short distance) throws Exception {
            // Metadata TCP and audio UDP can race; retry the independently constructed source packet.
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            byte[] iv = new byte[16];
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] ciphertext = cipher.doFinal(opus);
            byte[] data = Arrays.copyOf(iv, 16 + ciphertext.length);
            System.arraycopy(ciphertext, 0, data, 16, ciphertext.length);
            for (int retry = 0; retry < 10 && frames.isEmpty(); retry++) {
                send(new SourceAudioPacket(++sequence, (byte) 0, data, source, distance));
                LockSupport.parkNanos(20_000_000);
            }
        }

        byte[] decrypt(byte[] frame) throws Exception {
            var cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(frame, 0, 16));
            return cipher.doFinal(frame, 16, frame.length - 16);
        }

        @Override public void close() { client.close(); udp.close(); }
    }
}
