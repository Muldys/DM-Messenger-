package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * C2S payload for all group management actions triggered from the client UI.
 */
public record GroupActionPayload(String action, long groupId, String arg1, String arg2) implements CustomPacketPayload {
    public static final Type<GroupActionPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "group_action"));

    public static final StreamCodec<RegistryFriendlyByteBuf, GroupActionPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.GROUP_ACTION, GroupActionPayload::toProtocol, GroupActionPayload::fromProtocol
    );

    public Messages.GroupAction toProtocol() {
        return new Messages.GroupAction(action, groupId, arg1, arg2);
    }

    private static GroupActionPayload fromProtocol(Messages.GroupAction value) {
        return new GroupActionPayload(value.action(), value.groupId(), value.arg1(), value.arg2());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
