package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C push payload when a new private message arrives or a dialog is marked read.
 */
public record MessengerEventPayload(
        String peerUuid,
        String peerName,
        String peerPrefix,
        boolean online,
        MessengerHistoryPayload.MessageEntry message
) implements CustomPacketPayload {
    public static final Type<MessengerEventPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "messenger_event"));

    public static final StreamCodec<FriendlyByteBuf, MessengerEventPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.MESSENGER_EVENT, MessengerEventPayload::toProtocol, MessengerEventPayload::fromProtocol
    );

    public Messages.MessengerEvent toProtocol() {
        return new Messages.MessengerEvent(peerUuid, peerName, peerPrefix, online, message.toProtocol());
    }

    public static MessengerEventPayload fromProtocol(Messages.MessengerEvent value) {
        return new MessengerEventPayload(value.peerUuid(), value.peerName(), value.peerPrefix(), value.online(),
                MessengerHistoryPayload.MessageEntry.fromProtocol(value.message()));
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
