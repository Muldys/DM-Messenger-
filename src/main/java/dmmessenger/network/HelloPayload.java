package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.ProtocolVersion;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record HelloPayload(int protocol, int capabilities) implements CustomPacketPayload {
    public static final int PROTOCOL = ProtocolVersion.CURRENT;
    public static final int SUPPORTED_CAPABILITIES = ProtocolVersion.SUPPORTED_CAPABILITIES;

    public static final Type<HelloPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "hello_v1"));

    public static final StreamCodec<FriendlyByteBuf, HelloPayload> CODEC = FabricPayloadCodec.bindServerbound(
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
