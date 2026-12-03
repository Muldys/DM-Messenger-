package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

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

    public static final PacketCodec<RegistryByteBuf, GroupsSnapshotPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.GROUPS_SNAPSHOT, GroupsSnapshotPayload::toProtocol, GroupsSnapshotPayload::fromProtocol
    );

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
        public static final PacketCodec<RegistryByteBuf, GroupEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.GROUP_ENTRY, GroupEntry::toProtocol, GroupEntry::fromProtocol
        );

        Messages.GroupEntry toProtocol() {
            return new Messages.GroupEntry(id, name, ownerUuid, ownerName, hasPassword, memberCount, isMember,
                    chatColor);
        }

        static GroupEntry fromProtocol(Messages.GroupEntry value) {
            return new GroupEntry(value.id(), value.name(), value.ownerUuid(), value.ownerName(), value.hasPassword(),
                    value.memberCount(), value.isMember(), value.chatColor());
        }
    }

    private Messages.GroupsSnapshot toProtocol() {
        return new Messages.GroupsSnapshot(maxGroups, myGroups.stream().map(GroupEntry::toProtocol).toList(),
                searchResults.stream().map(GroupEntry::toProtocol).toList(), statusMessage, isError, canAdminDelete);
    }

    private static GroupsSnapshotPayload fromProtocol(Messages.GroupsSnapshot value) {
        return new GroupsSnapshotPayload(value.maxGroups(),
                value.myGroups().stream().map(GroupEntry::fromProtocol).toList(),
                value.searchResults().stream().map(GroupEntry::fromProtocol).toList(), value.statusMessage(),
                value.isError(), value.canAdminDelete());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
