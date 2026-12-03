package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * S2C payload delivering compressed voice audio bytes to an authorized participant.
 */
public record VoiceDataPayload(long voiceId, int durationMs, byte[] audioData) implements CustomPayload {
    public static final Id<VoiceDataPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_data"));

    public static final PacketCodec<RegistryByteBuf, VoiceDataPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.VOICE_DATA, VoiceDataPayload::toProtocol, VoiceDataPayload::fromProtocol
    );

    private Messages.VoiceData toProtocol() {
        return new Messages.VoiceData(voiceId, durationMs, audioData);
    }

    private static VoiceDataPayload fromProtocol(Messages.VoiceData value) {
        return new VoiceDataPayload(value.voiceId(), value.durationMs(), value.audioData());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
