package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;
import net.minecraft.text.TextCodecs;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * S2C payload delivering a formatted chat message to a specific client tab.
 */
public record TabMessagePayload(String tabId, Text message) implements CustomPayload {
    public static final Id<TabMessagePayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "tab_message"));

    public static final PacketCodec<RegistryByteBuf, TabMessagePayload> CODEC = PacketCodec.tuple(
            PacketCodecs.STRING, TabMessagePayload::tabId,
            TextCodecs.PACKET_CODEC, TabMessagePayload::message,
            TabMessagePayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
