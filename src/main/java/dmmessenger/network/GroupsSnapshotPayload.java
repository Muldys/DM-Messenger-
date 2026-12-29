package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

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
) implements CustomPacketPayload {
    public static final Type<GroupsSnapshotPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "groups_snapshot"));

    public static final StreamCodec<RegistryFriendlyByteBuf, GroupsSnapshotPayload> CODEC = FabricPayloadCodec.bind(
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
        public static final StreamCodec<RegistryFriendlyByteBuf, GroupEntry> CODEC = FabricPayloadCodec.bind(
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

    public static GroupsSnapshotPayload fromProtocol(Messages.GroupsSnapshot value) {
        return new GroupsSnapshotPayload(value.maxGroups(),
                value.myGroups().stream().map(GroupEntry::fromProtocol).toList(),
                value.searchResults().stream().map(GroupEntry::fromProtocol).toList(), value.statusMessage(),
                value.isError(), value.canAdminDelete());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
