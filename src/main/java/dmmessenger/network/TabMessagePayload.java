package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.text.Text;
import net.minecraft.text.TextCodecs;
import net.minecraft.util.Identifier;

/**
 * S2C payload delivering a formatted chat message to a specific client tab.
 */
public record TabMessagePayload(String tabId, Text message) implements CustomPayload {
    public static final Id<TabMessagePayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "tab_message"));

    public static final PacketCodec<RegistryByteBuf, TabMessagePayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.tabMessage(FabricPayloadCodec.platformCodec(TextCodecs.PACKET_CODEC)),
            TabMessagePayload::toProtocol, TabMessagePayload::fromProtocol
    );

    private Messages.TabMessage<Text> toProtocol() {
        return new Messages.TabMessage<>(tabId, message);
    }

    private static TabMessagePayload fromProtocol(Messages.TabMessage<Text> value) {
        return new TabMessagePayload(value.tabId(), value.message());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
