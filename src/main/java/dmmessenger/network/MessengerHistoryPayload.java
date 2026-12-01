package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

import java.util.List;

/**
 * S2C payload delivering a page of private message history for an open dialog.
 */
public record MessengerHistoryPayload(
        String peerUuid,
        String peerName,
        String peerPrefix,
        boolean online,
        boolean hasMore,
        List<MessageEntry> messages
) implements CustomPayload {
    public static final Id<MessengerHistoryPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "messenger_history"));

    public record MessageEntry(
            long id,
            boolean outgoing,
            String body,
            long voiceId,
            int voiceDurationMs,
            long createdAt,
            boolean read
    ) {
        public static final PacketCodec<RegistryByteBuf, MessageEntry> CODEC =
                PacketCodec.ofStatic(MessageEntry::write, MessageEntry::read);

        private static void write(RegistryByteBuf buf, MessageEntry e) {
            buf.writeVarLong(e.id());
            buf.writeBoolean(e.outgoing());
            buf.writeString(e.body());
            buf.writeVarLong(e.voiceId());
            buf.writeVarInt(e.voiceDurationMs());
            buf.writeVarLong(e.createdAt());
            buf.writeBoolean(e.read());
        }

        private static MessageEntry read(RegistryByteBuf buf) {
            return new MessageEntry(
                    buf.readVarLong(),
                    buf.readBoolean(),
                    buf.readString(),
                    buf.readVarLong(),
                    buf.readVarInt(),
                    buf.readVarLong(),
                    buf.readBoolean());
        }
    }

    public static final PacketCodec<RegistryByteBuf, MessengerHistoryPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, MessengerHistoryPayload::peerUuid,
            PacketCodecs.STRING, MessengerHistoryPayload::peerName,
            PacketCodecs.STRING, MessengerHistoryPayload::peerPrefix,
            PacketCodecs.BOOL, MessengerHistoryPayload::online,
            PacketCodecs.BOOL, MessengerHistoryPayload::hasMore,
            MessageEntry.CODEC.collect(PacketCodecs.toList()), MessengerHistoryPayload::messages,
            MessengerHistoryPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
