package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * S2C push payload when a new private message arrives or a dialog is marked read.
 */
public record MessengerEventPayload(
        String peerUuid,
        String peerName,
        String peerPrefix,
        boolean online,
        MessengerHistoryPayload.MessageEntry message
) implements CustomPayload {
    public static final Id<MessengerEventPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "messenger_event"));

    public static final PacketCodec<RegistryByteBuf, MessengerEventPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.MESSENGER_EVENT, MessengerEventPayload::toProtocol, MessengerEventPayload::fromProtocol
    );

    private Messages.MessengerEvent toProtocol() {
        return new Messages.MessengerEvent(peerUuid, peerName, peerPrefix, online, message.toProtocol());
    }

    private static MessengerEventPayload fromProtocol(Messages.MessengerEvent value) {
        return new MessengerEventPayload(value.peerUuid(), value.peerName(), value.peerPrefix(), value.online(),
                MessengerHistoryPayload.MessageEntry.fromProtocol(value.message()));
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
