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
        List<MemberEntry> members
) implements CustomPayload {
    public static final Id<GroupDetailsPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "group_details"));

    public record MemberEntry(String uuid, String name) {
        public static final PacketCodec<RegistryByteBuf, MemberEntry> CODEC = PacketCodec.tuple(
                PacketCodecs.STRING, MemberEntry::uuid,
                PacketCodecs.STRING, MemberEntry::name,
                MemberEntry::new
        );
    }

    public static final PacketCodec<RegistryByteBuf, GroupDetailsPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_LONG, GroupDetailsPayload::groupId,
            PacketCodecs.STRING, GroupDetailsPayload::name,
            PacketCodecs.STRING, GroupDetailsPayload::ownerUuid,
            PacketCodecs.STRING, GroupDetailsPayload::ownerName,
            PacketCodecs.BOOL, GroupDetailsPayload::hasPassword,
            MemberEntry.CODEC.collect(PacketCodecs.toList()), GroupDetailsPayload::members,
            GroupDetailsPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
