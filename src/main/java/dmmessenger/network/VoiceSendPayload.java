package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * C2S payload uploading a recorded compressed voice message to the server.
 */
public record VoiceSendPayload(String targetUuid, int durationMs, byte[] audioData) implements CustomPayload {
    public static final int MAX_BYTES = 1_048_576;
    public static final Id<VoiceSendPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_send"));

    public static final PacketCodec<RegistryByteBuf, VoiceSendPayload> CODEC = PacketCodec.tuple(
            dmmessenger.security.InputRules.string(64), VoiceSendPayload::targetUuid,
            PacketCodecs.VAR_INT, VoiceSendPayload::durationMs,
            PacketCodecs.byteArray(MAX_BYTES), VoiceSendPayload::audioData,
            VoiceSendPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
