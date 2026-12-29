package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.WireLimits;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import dmmessenger.protocol.V4Codecs;

/**
 * C2S payload uploading a recorded compressed voice message to the server.
 */
public record VoiceSendPayload(String targetUuid, int durationMs, byte[] audioData) implements CustomPacketPayload {
    public static final int MAX_BYTES = WireLimits.MAX_VOICE_BYTES;

    public static final Type<VoiceSendPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "voice_send"));

    public static final StreamCodec<RegistryFriendlyByteBuf, VoiceSendPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.VOICE_SEND, VoiceSendPayload::toProtocol, VoiceSendPayload::fromProtocol
    );

    public Messages.VoiceSend toProtocol() {
        return new Messages.VoiceSend(targetUuid, durationMs, audioData);
    }

    private static VoiceSendPayload fromProtocol(Messages.VoiceSend value) {
        return new VoiceSendPayload(value.targetUuid(), value.durationMs(), value.audioData());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
