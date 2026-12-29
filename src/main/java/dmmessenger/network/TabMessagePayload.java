package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C payload delivering a formatted chat message to a specific client tab.
 */
public record TabMessagePayload(String tabId, Component message) implements CustomPacketPayload {
    public static final Type<TabMessagePayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "tab_message"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TabMessagePayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.tabMessage(FabricPayloadCodec.platformCodec(ComponentSerialization.TRUSTED_CONTEXT_FREE_STREAM_CODEC)),
            TabMessagePayload::toProtocol, TabMessagePayload::fromProtocol
    );

    private Messages.TabMessage<Component> toProtocol() {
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
