package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.WireLimits;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * C2S payload uploading a recorded compressed voice message to the server.
 */
public record VoiceSendPayload(String targetUuid, int durationMs, byte[] audioData) implements CustomPayload {
    public static final int MAX_BYTES = WireLimits.MAX_VOICE_BYTES;

    public static final Id<VoiceSendPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_send"));

    public static final PacketCodec<RegistryByteBuf, VoiceSendPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.VOICE_SEND, VoiceSendPayload::toProtocol, VoiceSendPayload::fromProtocol
    );

    public Messages.VoiceSend toProtocol() {
        return new Messages.VoiceSend(targetUuid, durationMs, audioData);
    }

    private static VoiceSendPayload fromProtocol(Messages.VoiceSend value) {
        return new VoiceSendPayload(value.targetUuid(), value.durationMs(), value.audioData());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
