package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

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

    public record MemberEntry(String uuid, String name, boolean moderator) {
        public MemberEntry(String uuid, String name) { this(uuid, name, false); }
        public static final PacketCodec<RegistryByteBuf, MemberEntry> CODEC = PacketCodec.tuple(
                PacketCodecs.STRING, MemberEntry::uuid,
                PacketCodecs.STRING, MemberEntry::name,
                PacketCodecs.BOOL, MemberEntry::moderator,
                MemberEntry::new
        );
    }

    public static final PacketCodec<RegistryByteBuf, GroupDetailsPayload> CODEC =
            PacketCodec.ofStatic(GroupDetailsPayload::write, GroupDetailsPayload::read);

    private static void write(RegistryByteBuf buf, GroupDetailsPayload value) {
        buf.writeVarLong(value.groupId());
        buf.writeString(value.name());
        buf.writeString(value.ownerUuid());
        buf.writeString(value.ownerName());
        buf.writeBoolean(value.hasPassword());
        buf.writeBoolean(value.voiceEnabled());
        buf.writeInt(value.chatColor());
        MemberEntry.CODEC.collect(PacketCodecs.toList()).encode(buf, value.members());
    }

    private static GroupDetailsPayload read(RegistryByteBuf buf) {
        return new GroupDetailsPayload(buf.readVarLong(), buf.readString(), buf.readString(),
                buf.readString(), buf.readBoolean(), buf.readBoolean(), buf.readInt(),
                MemberEntry.CODEC.collect(PacketCodecs.toList()).decode(buf));
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
