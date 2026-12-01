package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * S2C payload instructing the client to open the Groups main menu.
 */
public record OpenGroupsGuiPayload(int nonce) implements CustomPayload {
    public static final Id<OpenGroupsGuiPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "open_groups_gui"));

    public static final PacketCodec<RegistryByteBuf, OpenGroupsGuiPayload> CODEC = PacketCodec.tuple(
            PacketCodecs.VAR_INT, OpenGroupsGuiPayload::nonce,
            OpenGroupsGuiPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
