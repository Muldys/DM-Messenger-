package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C payload sending full details and member list for a specific group.
 */
public record GroupDetailsPayload(
        long groupId,
        String name,
        String ownerUuid,
        String ownerName,
        boolean hasPassword,
        boolean voiceEnabled,
        int chatColor,
        List<MemberEntry> members,
        int groupMode
) implements CustomPacketPayload {
    public GroupDetailsPayload(long groupId, String name, String ownerUuid, String ownerName, boolean hasPassword,
                               boolean voiceEnabled, int chatColor, List<MemberEntry> members) {
        this(groupId, name, ownerUuid, ownerName, hasPassword, voiceEnabled, chatColor, members, 2);
    }
    public static final Type<GroupDetailsPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "group_details"));

    public static final StreamCodec<FriendlyByteBuf, GroupDetailsPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.GROUP_DETAILS, GroupDetailsPayload::toProtocol, GroupDetailsPayload::fromProtocol
    );

    public record MemberEntry(String uuid, String name, boolean moderator) {
        public MemberEntry(String uuid, String name) {
            this(uuid, name, false);
        }

        public static final StreamCodec<FriendlyByteBuf, MemberEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.MEMBER_ENTRY, MemberEntry::toProtocol, MemberEntry::fromProtocol
        );

        Messages.MemberEntry toProtocol() {
            return new Messages.MemberEntry(uuid, name, moderator);
        }

        static MemberEntry fromProtocol(Messages.MemberEntry value) {
            return new MemberEntry(value.uuid(), value.name(), value.moderator());
        }
    }

    public Messages.GroupDetails toProtocol() {
        return new Messages.GroupDetails(groupId, name, ownerUuid, ownerName, hasPassword, voiceEnabled, chatColor,
                members.stream().map(MemberEntry::toProtocol).toList(), groupMode);
    }

    public static GroupDetailsPayload fromProtocol(Messages.GroupDetails value) {
        return new GroupDetailsPayload(value.groupId(), value.name(), value.ownerUuid(), value.ownerName(),
                value.hasPassword(), value.voiceEnabled(), value.chatColor(),
                value.members().stream().map(MemberEntry::fromProtocol).toList(), value.groupMode());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
