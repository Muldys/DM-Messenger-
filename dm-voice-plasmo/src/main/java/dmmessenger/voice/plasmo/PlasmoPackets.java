package dmmessenger.voice.plasmo;

import su.plo.voice.proto.data.audio.capture.CaptureInfo;
import su.plo.voice.proto.data.audio.capture.VoiceActivation;
import su.plo.voice.proto.data.audio.codec.CodecInfo;
import su.plo.voice.proto.data.audio.line.VoiceSourceLine;
import su.plo.voice.proto.data.audio.source.PlayerSourceInfo;
import su.plo.voice.proto.data.audio.source.DirectSourceInfo;
import su.plo.slib.api.entity.player.McGameProfile;
import su.plo.voice.proto.data.config.PlayerIconConfig;
import su.plo.voice.proto.data.encryption.EncryptionInfo;
import su.plo.voice.proto.data.player.VoicePlayerInfo;
import su.plo.voice.proto.packets.tcp.clientbound.ConfigPacket;
import su.plo.voice.proto.packets.tcp.clientbound.SourceInfoPacket;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Packet construction for the explicitly supported Plasmo Voice 2.1.17 client. */
public final class PlasmoPackets {
    public static final String CHANNEL = "plasmo:voice/v2";
    public static final String FLAG_CHANNEL = "plasmo:voice/v2/installed";
    public static final String CLIENT_VERSION = "2.1.17";
    public static final String MINECRAFT_VERSION = "1.20.1";
    public static final int SAMPLE_RATE = 48_000;
    public static final int BITRATE = 48_000;
    public static final int MTU_SIZE = 1_024;

    private PlasmoPackets() { }

    public static String groupName(UUID scope) { return "groups"; }
    public static UUID groupActivationId(UUID scope) { return VoiceActivation.generateId(groupName(scope)); }
    public static UUID groupLineId(UUID scope) { return VoiceSourceLine.generateId(groupName(scope)); }
    public static VoiceActivation groupActivation(UUID scope, int distance) {
        return new VoiceActivation(groupName(scope), "pv.activation.groups", "plasmovoice:textures/icons/microphone_group.png",
                List.of(distance), distance, false, false, true, null, 2);
    }
    public static VoiceSourceLine groupLine(UUID scope) {
        return new VoiceSourceLine(groupName(scope), "pv.activation.groups", "plasmovoice:textures/icons/speaker_group.png", 1, 2, null);
    }

    public static UUID proximityActivationId() {
        return VoiceActivation.PROXIMITY_ID;
    }

    public static UUID proximityLineId() {
        return VoiceSourceLine.PROXIMITY_ID;
    }

    /** The caller supplies encryption metadata already wrapped for this player's public key. */
    public static ConfigPacket proximityConfig(UUID serverId, EncryptionInfo encryption, int distance,
                                               Map<String, Boolean> permissions) {
        return proximityConfig(serverId, encryption, distance, MTU_SIZE, permissions);
    }

    public static ConfigPacket proximityConfig(UUID serverId, EncryptionInfo encryption, int distance,
                                               int mtuSize, Map<String, Boolean> permissions) {
        if (distance < 1 || distance > Short.MAX_VALUE) {
            throw new IllegalArgumentException("Proximity distance must be between 1 and 32767");
        }
        if (mtuSize < 510 || mtuSize > 1_400) {
            throw new IllegalArgumentException("MTU size must be between 510 and 1400");
        }
        Objects.requireNonNull(encryption, "encryption");
        var codec = new CodecInfo("opus", Map.of("mode", "VOIP", "bitrate", Integer.toString(BITRATE)));
        var activation = new VoiceActivation("proximity", "pv.activation.proximity",
                "plasmovoice:textures/icons/microphone.png", List.of(distance), distance,
                true, false, true, null, 1);
        var line = new VoiceSourceLine("proximity", "pv.activation.proximity",
                "plasmovoice:textures/icons/speaker.png", 1.0, 1, null);
        return new ConfigPacket(Objects.requireNonNull(serverId, "serverId"),
                new CaptureInfo(SAMPLE_RATE, mtuSize, codec), encryption, Set.of(line), Set.of(activation),
                Map.copyOf(permissions), new PlayerIconConfig());
    }

    public static SourceInfoPacket playerSource(UUID sourceId, VoicePlayerInfo info) {
        return playerSource(sourceId, info, proximityLineId());
    }
    public static SourceInfoPacket groupSource(UUID sourceId, VoicePlayerInfo info) {
        return new SourceInfoPacket(new DirectSourceInfo("dm_messenger", sourceId, groupLineId(null), null,
                (byte)0, new CodecInfo("opus", Map.of()), false, true, 0,
                new McGameProfile(info.getPlayerId(), info.getPlayerNick(), List.of()), null, null, true));
    }
    public static SourceInfoPacket playerSource(UUID sourceId, VoicePlayerInfo info, UUID lineId) {
        return new SourceInfoPacket(new PlayerSourceInfo("dm_messenger",
                Objects.requireNonNull(sourceId, "sourceId"), Objects.requireNonNull(lineId, "lineId"), null,
                (byte) 0, new CodecInfo("opus", Map.of()), false, true, 0, Objects.requireNonNull(info, "info")));
    }
}
