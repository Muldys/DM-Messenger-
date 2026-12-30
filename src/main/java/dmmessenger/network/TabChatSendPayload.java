package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S payload sending a chat message from the currently active client tab.
 */
public record TabChatSendPayload(String tabId, String message) implements CustomPacketPayload {
    public static final Type<TabChatSendPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "tab_chat_send"));

    public static final StreamCodec<FriendlyByteBuf, TabChatSendPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.TAB_CHAT_SEND, TabChatSendPayload::toProtocol, TabChatSendPayload::fromProtocol
    );

    public Messages.TabChatSend toProtocol() {
        return new Messages.TabChatSend(tabId, message);
    }

    private static TabChatSendPayload fromProtocol(Messages.TabChatSend value) {
        return new TabChatSendPayload(value.tabId(), value.message());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
