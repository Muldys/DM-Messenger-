package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * C2S payload sending a chat message from the currently active client tab.
 */
public record TabChatSendPayload(String tabId, String message) implements CustomPayload {
    public static final Id<TabChatSendPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "tab_chat_send"));

    public static final PacketCodec<RegistryByteBuf, TabChatSendPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.TAB_CHAT_SEND, TabChatSendPayload::toProtocol, TabChatSendPayload::fromProtocol
    );

    public Messages.TabChatSend toProtocol() {
        return new Messages.TabChatSend(tabId, message);
    }

    private static TabChatSendPayload fromProtocol(Messages.TabChatSend value) {
        return new TabChatSendPayload(value.tabId(), value.message());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
