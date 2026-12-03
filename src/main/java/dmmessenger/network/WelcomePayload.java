package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record WelcomePayload(int protocol, int capabilities) implements CustomPayload {
    public static final Id<WelcomePayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "welcome_v1"));

    public static final PacketCodec<RegistryByteBuf, WelcomePayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.WELCOME, WelcomePayload::toProtocol, WelcomePayload::fromProtocol
    );

    private Messages.Welcome toProtocol() {
        return new Messages.Welcome(protocol, capabilities);
    }

    private static WelcomePayload fromProtocol(Messages.Welcome value) {
        return new WelcomePayload(value.protocol(), value.capabilities());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
