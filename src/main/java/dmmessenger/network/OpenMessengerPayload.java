package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C payload instructing the client to open the SoT Messenger screen, optionally preselecting a peer.
 */
public record OpenMessengerPayload(String initialPeerUuid, String initialPeerName) implements CustomPacketPayload {
    public static final Type<OpenMessengerPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "open_messenger"));

    public static final StreamCodec<RegistryFriendlyByteBuf, OpenMessengerPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.OPEN_MESSENGER, OpenMessengerPayload::toProtocol, OpenMessengerPayload::fromProtocol
    );

    private Messages.OpenMessenger toProtocol() {
        return new Messages.OpenMessenger(initialPeerUuid, initialPeerName);
    }

    public static OpenMessengerPayload fromProtocol(Messages.OpenMessenger value) {
        return new OpenMessengerPayload(value.initialPeerUuid(), value.initialPeerName());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
