package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

/**
 * C2S payload sending a chat message from the currently active client tab.
 */
public record TabChatSendPayload(String tabId, String message) implements CustomPayload {
    public static final Id<TabChatSendPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "tab_chat_send"));

    public static final PacketCodec<RegistryByteBuf, TabChatSendPayload> CODEC = PacketCodec.tuple(
            dmmessenger.security.InputRules.string(64), TabChatSendPayload::tabId,
            dmmessenger.security.InputRules.string(2000), TabChatSendPayload::message,
            TabChatSendPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
