package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * C2S payload for messenger actions: LOAD_DIALOGS, LOAD_HISTORY, SEND_TEXT, MARK_READ, OPEN_BY_NAME.
 */
public record MessengerActionPayload(String action, String targetUuid, long beforeId, String text) implements CustomPacketPayload {
    public static final Type<MessengerActionPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "messenger_action"));

    public static final StreamCodec<FriendlyByteBuf, MessengerActionPayload> CODEC = FabricPayloadCodec.bindServerbound(
            V4Codecs.MESSENGER_ACTION, MessengerActionPayload::toProtocol, MessengerActionPayload::fromProtocol
    );

    public Messages.MessengerAction toProtocol() {
        return new Messages.MessengerAction(action, targetUuid, beforeId, text);
    }

    private static MessengerActionPayload fromProtocol(Messages.MessengerAction value) {
        return new MessengerActionPayload(value.action(), value.targetUuid(), value.beforeId(), value.text());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
