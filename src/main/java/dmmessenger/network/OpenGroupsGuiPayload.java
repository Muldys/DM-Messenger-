package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C payload instructing the client to open the Groups main menu.
 */
public record OpenGroupsGuiPayload(int nonce) implements CustomPacketPayload {
    public static final Type<OpenGroupsGuiPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "open_groups_gui"));

    public static final StreamCodec<FriendlyByteBuf, OpenGroupsGuiPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.OPEN_GROUPS_GUI, OpenGroupsGuiPayload::toProtocol, OpenGroupsGuiPayload::fromProtocol
    );

    public Messages.OpenGroupsGui toProtocol() {
        return new Messages.OpenGroupsGui(nonce);
    }

    public static OpenGroupsGuiPayload fromProtocol(Messages.OpenGroupsGui value) {
        return new OpenGroupsGuiPayload(value.nonce());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
