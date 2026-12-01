package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * S2C payload delivering compressed voice audio bytes to an authorized participant.
 */
public record VoiceDataPayload(long voiceId, int durationMs, byte[] audioData) implements CustomPayload {
    public static final Id<VoiceDataPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_data"));

    public static final PacketCodec<RegistryByteBuf, VoiceDataPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_LONG, VoiceDataPayload::voiceId,
            PacketCodecs.VAR_INT, VoiceDataPayload::durationMs,
            PacketCodecs.byteArray(VoiceSendPayload.MAX_BYTES), VoiceDataPayload::audioData,
            VoiceDataPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
