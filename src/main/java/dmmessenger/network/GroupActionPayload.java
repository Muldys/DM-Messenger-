package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * C2S payload for all group management actions triggered from the client UI.
 */
public record GroupActionPayload(String action, long groupId, String arg1, String arg2) implements CustomPayload {
    public static final Id<GroupActionPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "group_action"));

    public static final PacketCodec<RegistryByteBuf, GroupActionPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.GROUP_ACTION, GroupActionPayload::toProtocol, GroupActionPayload::fromProtocol
    );

    public Messages.GroupAction toProtocol() {
        return new Messages.GroupAction(action, groupId, arg1, arg2);
    }

    private static GroupActionPayload fromProtocol(Messages.GroupAction value) {
        return new GroupActionPayload(value.action(), value.groupId(), value.arg1(), value.arg2());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
