package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * C2S payload for all group management actions triggered from the client UI.
 */
public record GroupActionPayload(String action, long groupId, String arg1, String arg2) implements CustomPayload {
    public static final Id<GroupActionPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "group_action"));

    public static final PacketCodec<RegistryByteBuf, GroupActionPayload> CODEC = PacketCodec.tuple(
            dmmessenger.security.InputRules.string(32), GroupActionPayload::action,
            PacketCodecs.VAR_LONG, GroupActionPayload::groupId,
            dmmessenger.security.InputRules.string(512), GroupActionPayload::arg1,
            dmmessenger.security.InputRules.string(128), GroupActionPayload::arg2,
            GroupActionPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
