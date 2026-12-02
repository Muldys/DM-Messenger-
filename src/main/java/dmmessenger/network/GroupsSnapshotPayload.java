package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

import java.util.List;

/**
 * S2C payload synchronizing the player's own groups, search results, and status feedback.
 */
public record GroupsSnapshotPayload(
        int maxGroups,
        List<GroupEntry> myGroups,
        List<GroupEntry> searchResults,
        String statusMessage,
        boolean isError,
        boolean canAdminDelete
) implements CustomPayload {
    public static final Id<GroupsSnapshotPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "groups_snapshot"));

    public record GroupEntry(
            long id,
            String name,
            String ownerUuid,
            String ownerName,
            boolean hasPassword,
            int memberCount,
            boolean isMember,
            int chatColor
    ) {
        public static final PacketCodec<RegistryByteBuf, GroupEntry> CODEC =
                PacketCodec.ofStatic(GroupEntry::write, GroupEntry::read);

        private static void write(RegistryByteBuf buf, GroupEntry e) {
            buf.writeVarLong(e.id());
            buf.writeString(e.name());
            buf.writeString(e.ownerUuid());
            buf.writeString(e.ownerName());
            buf.writeBoolean(e.hasPassword());
            buf.writeVarInt(e.memberCount());
            buf.writeBoolean(e.isMember());
            buf.writeInt(e.chatColor());
        }

        private static GroupEntry read(RegistryByteBuf buf) {
            return new GroupEntry(
                    buf.readVarLong(),
                    buf.readString(),
                    buf.readString(),
                    buf.readString(),
                    buf.readBoolean(),
                    buf.readVarInt(),
                    buf.readBoolean(), buf.readInt());
        }
    }

    public static final PacketCodec<RegistryByteBuf, GroupsSnapshotPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_INT, GroupsSnapshotPayload::maxGroups,
            GroupEntry.CODEC.collect(PacketCodecs.toList()), GroupsSnapshotPayload::myGroups,
            GroupEntry.CODEC.collect(PacketCodecs.toList()), GroupsSnapshotPayload::searchResults,
            PacketCodecs.STRING, GroupsSnapshotPayload::statusMessage,
            PacketCodecs.BOOL, GroupsSnapshotPayload::isError,
            PacketCodecs.BOOL, GroupsSnapshotPayload::canAdminDelete,
            GroupsSnapshotPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
