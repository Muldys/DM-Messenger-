package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record VoiceAvailabilityPayload(Messages.VoiceAvailability availability) implements CustomPayload {
    public static final Id<VoiceAvailabilityPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "voice_availability"));

    public static final PacketCodec<RegistryByteBuf, VoiceAvailabilityPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.VOICE_AVAILABILITY, VoiceAvailabilityPayload::availability, VoiceAvailabilityPayload::new
    );

    @Override
    public Id<VoiceAvailabilityPayload> getId() {
        return ID;
    }
}
