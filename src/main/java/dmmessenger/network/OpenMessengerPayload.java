package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * S2C payload instructing the client to open the SoT Messenger screen, optionally preselecting a peer.
 */
public record OpenMessengerPayload(String initialPeerUuid, String initialPeerName) implements CustomPayload {
    public static final Id<OpenMessengerPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "open_messenger"));

    public static final PacketCodec<RegistryByteBuf, OpenMessengerPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.OPEN_MESSENGER, OpenMessengerPayload::toProtocol, OpenMessengerPayload::fromProtocol
    );

    private Messages.OpenMessenger toProtocol() {
        return new Messages.OpenMessenger(initialPeerUuid, initialPeerName);
    }

    private static OpenMessengerPayload fromProtocol(Messages.OpenMessenger value) {
        return new OpenMessengerPayload(value.initialPeerUuid(), value.initialPeerName());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
