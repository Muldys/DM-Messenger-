package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * C2S payload requesting on-demand download of a voice message by its database ID.
 */
public record VoiceRequestPayload(long voiceId) implements CustomPayload {
    public static final Id<VoiceRequestPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_request"));

    public static final PacketCodec<RegistryByteBuf, VoiceRequestPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_LONG, VoiceRequestPayload::voiceId,
            VoiceRequestPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
