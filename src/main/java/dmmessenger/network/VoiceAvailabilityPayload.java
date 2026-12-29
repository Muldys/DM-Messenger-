package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record VoiceAvailabilityPayload(Messages.VoiceAvailability availability) implements CustomPacketPayload {
    public static final Type<VoiceAvailabilityPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "voice_availability"));

    public static final StreamCodec<RegistryFriendlyByteBuf, VoiceAvailabilityPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.VOICE_AVAILABILITY, VoiceAvailabilityPayload::availability, VoiceAvailabilityPayload::new
    );

    @Override
    public Type<VoiceAvailabilityPayload> type() {
        return ID;
    }
}
