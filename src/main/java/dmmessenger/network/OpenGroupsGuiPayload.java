package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * S2C payload instructing the client to open the Groups main menu.
 */
public record OpenGroupsGuiPayload(int nonce) implements CustomPayload {
    public static final Id<OpenGroupsGuiPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "open_groups_gui"));

    public static final PacketCodec<RegistryByteBuf, OpenGroupsGuiPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.OPEN_GROUPS_GUI, OpenGroupsGuiPayload::toProtocol, OpenGroupsGuiPayload::fromProtocol
    );

    private Messages.OpenGroupsGui toProtocol() {
        return new Messages.OpenGroupsGui(nonce);
    }

    private static OpenGroupsGuiPayload fromProtocol(Messages.OpenGroupsGui value) {
        return new OpenGroupsGuiPayload(value.nonce());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
