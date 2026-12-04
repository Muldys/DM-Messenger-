package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * C2S payload requesting on-demand download of a voice message by its database ID.
 */
public record VoiceRequestPayload(long voiceId) implements CustomPayload {
    public static final Id<VoiceRequestPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_request"));

    public static final PacketCodec<RegistryByteBuf, VoiceRequestPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.VOICE_REQUEST, VoiceRequestPayload::toProtocol, VoiceRequestPayload::fromProtocol
    );

    public Messages.VoiceRequest toProtocol() {
        return new Messages.VoiceRequest(voiceId);
    }

    private static VoiceRequestPayload fromProtocol(Messages.VoiceRequest value) {
        return new VoiceRequestPayload(value.voiceId());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
