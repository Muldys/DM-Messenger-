package dmmessenger.voice.plasmo;

import com.google.common.io.ByteStreams;
import org.junit.jupiter.api.Test;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.data.encryption.EncryptionInfo;
import su.plo.voice.proto.data.player.VoicePlayerInfo;
import su.plo.voice.proto.packets.PacketDirection;
import su.plo.voice.proto.packets.tcp.PacketTcpCodec;
import su.plo.voice.proto.packets.tcp.clientbound.ConfigPacket;
import su.plo.voice.proto.packets.tcp.clientbound.SourceInfoPacket;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlasmoPacketsTest {
    @Test void configRoundTripsThroughPublishedClientCodec() throws Exception {
        UUID serverId = UUID.randomUUID();
        byte[] wrappedKey = new byte[256];
        var packet = PlasmoPackets.proximityConfig(serverId,
                new EncryptionInfo("AES/CBC/PKCS5Padding", wrappedKey), 24,
                Map.of("pv.activation.proximity", true));
        byte[] wire = PacketTcpCodec.encode(packet);
        assertEquals(3, Byte.toUnsignedInt(wire[0]));
        var decoded = assertInstanceOf(ConfigPacket.class, PacketTcpCodec.decode(ByteStreams.newDataInput(wire),
                PacketDirection.CLIENT).orElseThrow());
        assertEquals(serverId, decoded.getServerId());
        assertEquals(48_000, decoded.getCaptureInfo().getSampleRate());
        assertEquals("AES/CBC/PKCS5Padding", decoded.getEncryption().getAlgorithm());
        assertArrayEquals(wrappedKey, decoded.getEncryption().getData());
        var activation = decoded.getActivations().iterator().next();
        assertEquals(PlasmoPackets.proximityActivationId(), activation.getId());
        assertTrue(activation.isProximity());
        assertFalse(activation.isStereoSupported());
        assertEquals(24, activation.getDefaultDistance());
        assertEquals(PlasmoPackets.proximityLineId(), decoded.getSourceLines().iterator().next().getId());
        assertEquals(true, decoded.getPermissions().get("pv.activation.proximity"));
    }

    @Test void playerSourceRetainsSessionSourceAndPlayerIdentity() throws Exception {
        UUID sourceId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        var packet = PlasmoPackets.playerSource(sourceId,
                new VoicePlayerInfo(playerId, "Listener", true, false, true));
        byte[] wire = PacketTcpCodec.encode(packet);
        assertEquals(16, Byte.toUnsignedInt(wire[0]));
        var decoded = assertInstanceOf(SourceInfoPacket.class, PacketTcpCodec.decode(ByteStreams.newDataInput(wire),
                PacketDirection.CLIENT).orElseThrow());
        var source = assertInstanceOf(PlayerSourceInfo.class, decoded.getSourceInfo());
        assertEquals(sourceId, source.getId());
        assertEquals(playerId, source.getPlayerInfo().getPlayerId());
        assertTrue(source.getPlayerInfo().isMuted());
        assertTrue(source.getPlayerInfo().isMicrophoneMuted());
        assertFalse(source.isStereo());
        // An unchanged Plasmo client treats absent decoder metadata as raw PCM,
        // even when CaptureInfo already advertises an Opus encoder.
        assertNotNull(source.getDecoderInfo(), "Every live source must advertise its Opus decoder");
        assertEquals("opus", source.getDecoderInfo().getName());
    }

    @Test void refusesUnencryptedConfigAndOutOfWireRangeDistances() {
        var encryption = new EncryptionInfo("AES/CBC/PKCS5Padding", new byte[256]);
        assertThrows(NullPointerException.class,
                () -> PlasmoPackets.proximityConfig(UUID.randomUUID(), null, 24, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> PlasmoPackets.proximityConfig(UUID.randomUUID(), encryption, 0, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> PlasmoPackets.proximityConfig(UUID.randomUUID(), encryption, 32768, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> PlasmoPackets.proximityConfig(UUID.randomUUID(), encryption, 24, 509, Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> PlasmoPackets.proximityConfig(UUID.randomUUID(), encryption, 24, 1401, Map.of()));
    }
}
