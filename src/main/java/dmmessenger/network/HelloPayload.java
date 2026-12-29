package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.ProtocolVersion;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record HelloPayload(int protocol, int capabilities) implements CustomPacketPayload {
    public static final int PROTOCOL = ProtocolVersion.CURRENT;
    public static final int SUPPORTED_CAPABILITIES = ProtocolVersion.SUPPORTED_CAPABILITIES;

    public static final Type<HelloPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "hello_v1"));

    public static final StreamCodec<RegistryFriendlyByteBuf, HelloPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.HELLO, HelloPayload::message, HelloPayload::fromProtocol
    );

    public Messages.Hello message() {
        return new Messages.Hello(protocol, capabilities);
    }

    private static HelloPayload fromProtocol(Messages.Hello value) {
        return new HelloPayload(value.protocol(), value.capabilities());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
