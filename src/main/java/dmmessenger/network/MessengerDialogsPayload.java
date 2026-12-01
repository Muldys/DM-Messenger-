package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

import java.util.List;

/**
 * S2C payload delivering the left-hand list of dialogs and player search results.
 */
public record MessengerDialogsPayload(
        List<DialogEntry> dialogs,
        List<PlayerSearchEntry> searchResults
) implements CustomPayload {
    public static final Id<MessengerDialogsPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "messenger_dialogs"));

    public record DialogEntry(
            String peerUuid,
            String peerName,
            String peerPrefix,
            boolean online,
            String lastPreview,
            long lastMessageAt,
            int unreadCount
    ) {
        public static final PacketCodec<RegistryByteBuf, DialogEntry> CODEC =
                PacketCodec.ofStatic(DialogEntry::write, DialogEntry::read);

        private static void write(RegistryByteBuf buf, DialogEntry e) {
            buf.writeString(e.peerUuid());
            buf.writeString(e.peerName());
            buf.writeString(e.peerPrefix());
            buf.writeBoolean(e.online());
            buf.writeString(e.lastPreview());
            buf.writeVarLong(e.lastMessageAt());
            buf.writeVarInt(e.unreadCount());
        }

        private static DialogEntry read(RegistryByteBuf buf) {
            return new DialogEntry(
                    buf.readString(),
                    buf.readString(),
                    buf.readString(),
                    buf.readBoolean(),
                    buf.readString(),
                    buf.readVarLong(),
                    buf.readVarInt());
        }
    }

    public record PlayerSearchEntry(String uuid, String name, String prefix, boolean online) {
        public static final PacketCodec<RegistryByteBuf, PlayerSearchEntry> CODEC = PacketCodec.tuple(
                PacketCodecs.STRING, PlayerSearchEntry::uuid,
                PacketCodecs.STRING, PlayerSearchEntry::name,
                PacketCodecs.STRING, PlayerSearchEntry::prefix,
                PacketCodecs.BOOL, PlayerSearchEntry::online,
                PlayerSearchEntry::new
        );
    }

    public static final PacketCodec<RegistryByteBuf, MessengerDialogsPayload> CODEC = PacketCodec.tuple(
            DialogEntry.CODEC.collect(PacketCodecs.toList()), MessengerDialogsPayload::dialogs,
            PlayerSearchEntry.CODEC.collect(PacketCodecs.toList()), MessengerDialogsPayload::searchResults,
            MessengerDialogsPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
