package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

public record HelloPayload(int protocol, int capabilities) implements CustomPayload {
    // Group appearance fields and explicit text targets require matching client/server payloads.
    public static final int PROTOCOL = 4;
    // Stage 1 negotiates the connection only. It does not claim to implement tabs.
    public static final int SUPPORTED_CAPABILITIES = 0;
    public static final Id<HelloPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "hello_v1"));
    public static final PacketCodec<RegistryByteBuf, HelloPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_INT, HelloPayload::protocol,
            PacketCodecs.VAR_INT, HelloPayload::capabilities, HelloPayload::new);

    @Override
    public Id<? extends CustomPayload> getId() { return ID; }
}
