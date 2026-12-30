package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record WelcomePayload(int protocol, int capabilities) implements CustomPacketPayload {
    public static final Type<WelcomePayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "welcome_v1"));

    public static final StreamCodec<FriendlyByteBuf, WelcomePayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.WELCOME, WelcomePayload::toProtocol, WelcomePayload::fromProtocol
    );

    public Messages.Welcome toProtocol() {
        return new Messages.Welcome(protocol, capabilities);
    }

    private static WelcomePayload fromProtocol(Messages.Welcome value) {
        return new WelcomePayload(value.protocol(), value.capabilities());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
