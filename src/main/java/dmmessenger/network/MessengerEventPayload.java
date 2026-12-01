package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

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

    public static final PacketCodec<RegistryByteBuf, MessengerEventPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, MessengerEventPayload::peerUuid,
            PacketCodecs.STRING, MessengerEventPayload::peerName,
            PacketCodecs.STRING, MessengerEventPayload::peerPrefix,
            PacketCodecs.BOOL, MessengerEventPayload::online,
            MessengerHistoryPayload.MessageEntry.CODEC, MessengerEventPayload::message,
            MessengerEventPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
