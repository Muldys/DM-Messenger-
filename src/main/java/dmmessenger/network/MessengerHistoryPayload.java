package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import java.util.List;
import net.minecraft.network.FriendlyByteBuf;
import dmmessenger.network.StreamCodec;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * S2C payload delivering a page of private message history for an open dialog.
 */
public record MessengerHistoryPayload(
        String peerUuid,
        String peerName,
        String peerPrefix,
        boolean online,
        boolean hasMore,
        List<MessageEntry> messages
) implements CustomPacketPayload {
    public static final Type<MessengerHistoryPayload> ID = new Type<>(new ResourceLocation(DMMessenger.MOD_ID, "messenger_history"));

    public static final StreamCodec<FriendlyByteBuf, MessengerHistoryPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.MESSENGER_HISTORY, MessengerHistoryPayload::toProtocol, MessengerHistoryPayload::fromProtocol
    );

    public record MessageEntry(
            long id,
            boolean outgoing,
            String body,
            long voiceId,
            int voiceDurationMs,
            long createdAt,
            boolean read
    ) {
        public static final StreamCodec<FriendlyByteBuf, MessageEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.MESSAGE_ENTRY, MessageEntry::toProtocol, MessageEntry::fromProtocol
        );

        Messages.MessageEntry toProtocol() {
            return new Messages.MessageEntry(id, outgoing, body, voiceId, voiceDurationMs, createdAt, read);
        }

        static MessageEntry fromProtocol(Messages.MessageEntry value) {
            return new MessageEntry(value.id(), value.outgoing(), value.body(), value.voiceId(),
                    value.voiceDurationMs(), value.createdAt(), value.read());
        }
    }

    public Messages.MessengerHistory toProtocol() {
        return new Messages.MessengerHistory(peerUuid, peerName, peerPrefix, online, hasMore,
                messages.stream().map(MessageEntry::toProtocol).toList());
    }

    public static MessengerHistoryPayload fromProtocol(Messages.MessengerHistory value) {
        return new MessengerHistoryPayload(value.peerUuid(), value.peerName(), value.peerPrefix(), value.online(),
                value.hasMore(), value.messages().stream().map(MessageEntry::fromProtocol).toList());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
