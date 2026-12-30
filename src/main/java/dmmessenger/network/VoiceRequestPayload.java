package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S payload requesting on-demand download of a voice message by its database ID.
 */
public record VoiceRequestPayload(long voiceId) implements CustomPacketPayload {
    public static final Type<VoiceRequestPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "voice_request"));

    public static final StreamCodec<FriendlyByteBuf, VoiceRequestPayload> CODEC = FabricPayloadCodec.bindServerbound(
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
