package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C payload delivering compressed voice audio bytes to an authorized participant.
 */
public record VoiceDataPayload(long voiceId, int durationMs, byte[] audioData) implements CustomPacketPayload {
    public static final Type<VoiceDataPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "voice_data"));

    public static final StreamCodec<RegistryFriendlyByteBuf, VoiceDataPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.VOICE_DATA, VoiceDataPayload::toProtocol, VoiceDataPayload::fromProtocol
    );

    private Messages.VoiceData toProtocol() {
        return new Messages.VoiceData(voiceId, durationMs, audioData);
    }

    public static VoiceDataPayload fromProtocol(Messages.VoiceData value) {
        return new VoiceDataPayload(value.voiceId(), value.durationMs(), value.audioData());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
