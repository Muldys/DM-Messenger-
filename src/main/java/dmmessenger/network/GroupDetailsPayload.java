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
        List<MemberEntry> members
) implements CustomPayload {
    public static final Id<GroupDetailsPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "group_details"));

    public static final PacketCodec<RegistryByteBuf, GroupDetailsPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.GROUP_DETAILS, GroupDetailsPayload::toProtocol, GroupDetailsPayload::fromProtocol
    );

    public record MemberEntry(String uuid, String name, boolean moderator) {
        public MemberEntry(String uuid, String name) {
            this(uuid, name, false);
        }

        public static final PacketCodec<RegistryByteBuf, MemberEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.MEMBER_ENTRY, MemberEntry::toProtocol, MemberEntry::fromProtocol
        );

        Messages.MemberEntry toProtocol() {
            return new Messages.MemberEntry(uuid, name, moderator);
        }

        static MemberEntry fromProtocol(Messages.MemberEntry value) {
            return new MemberEntry(value.uuid(), value.name(), value.moderator());
        }
    }

    private Messages.GroupDetails toProtocol() {
        return new Messages.GroupDetails(groupId, name, ownerUuid, ownerName, hasPassword, voiceEnabled, chatColor,
                members.stream().map(MemberEntry::toProtocol).toList());
    }

    private static GroupDetailsPayload fromProtocol(Messages.GroupDetails value) {
        return new GroupDetailsPayload(value.groupId(), value.name(), value.ownerUuid(), value.ownerName(),
                value.hasPassword(), value.voiceEnabled(), value.chatColor(),
                value.members().stream().map(MemberEntry::fromProtocol).toList());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
