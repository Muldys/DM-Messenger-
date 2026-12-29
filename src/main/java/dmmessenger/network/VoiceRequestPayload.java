package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * C2S payload requesting on-demand download of a voice message by its database ID.
 */
public record VoiceRequestPayload(long voiceId) implements CustomPacketPayload {
    public static final Type<VoiceRequestPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "voice_request"));

    public static final StreamCodec<RegistryFriendlyByteBuf, VoiceRequestPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.VOICE_REQUEST, VoiceRequestPayload::toProtocol, VoiceRequestPayload::fromProtocol
    );

    public Messages.VoiceRequest toProtocol() {
        return new Messages.VoiceRequest(voiceId);
    }

    private static VoiceRequestPayload fromProtocol(Messages.VoiceRequest value) {
        return new VoiceRequestPayload(value.voiceId());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
