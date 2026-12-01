package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

public record WelcomePayload(int protocol, int capabilities) implements CustomPayload {
    public static final Id<WelcomePayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "welcome_v1"));
    public static final PacketCodec<RegistryByteBuf, WelcomePayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_INT, WelcomePayload::protocol,
            PacketCodecs.VAR_INT, WelcomePayload::capabilities, WelcomePayload::new);

    @Override
    public Id<? extends CustomPayload> getId() { return ID; }
}
