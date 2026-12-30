package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C payload delivering a formatted chat message to a specific client tab.
 */
public record TabMessagePayload(String tabId, Component message) implements CustomPacketPayload {
    public static final Type<TabMessagePayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "tab_message"));

    public static final StreamCodec<FriendlyByteBuf, TabMessagePayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.tabMessage(FabricPayloadCodec.platformCodec(FabricPayloadCodec.COMPONENT)),
            TabMessagePayload::toProtocol, TabMessagePayload::fromProtocol
    );

    public Messages.TabMessage<Component> toProtocol() {
        return new Messages.TabMessage<>(tabId, message);
    }

    private static TabMessagePayload fromProtocol(Messages.TabMessage<Component> value) {
        return new TabMessagePayload(value.tabId(), value.message());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
