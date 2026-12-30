package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record VoiceAvailabilityPayload(Messages.VoiceAvailability availability) implements CustomPacketPayload {
    public static final Type<VoiceAvailabilityPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "voice_availability"));

    public static final StreamCodec<FriendlyByteBuf, VoiceAvailabilityPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.VOICE_AVAILABILITY, VoiceAvailabilityPayload::availability, VoiceAvailabilityPayload::new
    );

    @Override
    public Type<VoiceAvailabilityPayload> type() {
        return ID;
    }
}
