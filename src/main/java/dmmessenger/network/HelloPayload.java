package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.ProtocolVersion;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record HelloPayload(int protocol, int capabilities) implements CustomPayload {
    public static final int PROTOCOL = ProtocolVersion.CURRENT;
    public static final int SUPPORTED_CAPABILITIES = ProtocolVersion.SUPPORTED_CAPABILITIES;

    public static final Id<HelloPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "hello_v1"));

    public static final PacketCodec<RegistryByteBuf, HelloPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.HELLO, HelloPayload::message, HelloPayload::fromProtocol
    );

    public Messages.Hello message() {
        return new Messages.Hello(protocol, capabilities);
    }

    private static HelloPayload fromProtocol(Messages.Hello value) {
        return new HelloPayload(value.protocol(), value.capabilities());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
