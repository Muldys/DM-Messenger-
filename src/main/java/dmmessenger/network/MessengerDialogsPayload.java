package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * S2C payload delivering the left-hand list of dialogs and player search results.
 */
public record MessengerDialogsPayload(
        List<DialogEntry> dialogs,
        List<PlayerSearchEntry> searchResults
) implements CustomPacketPayload {
    public static final Type<MessengerDialogsPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "messenger_dialogs"));

    public static final StreamCodec<RegistryFriendlyByteBuf, MessengerDialogsPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.MESSENGER_DIALOGS, MessengerDialogsPayload::toProtocol, MessengerDialogsPayload::fromProtocol
    );

    public record DialogEntry(
            String peerUuid,
            String peerName,
            String peerPrefix,
            boolean online,
            String lastPreview,
            long lastMessageAt,
            int unreadCount
    ) {
        public static final StreamCodec<RegistryFriendlyByteBuf, DialogEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.DIALOG_ENTRY, DialogEntry::toProtocol, DialogEntry::fromProtocol
        );

        Messages.DialogEntry toProtocol() {
            return new Messages.DialogEntry(peerUuid, peerName, peerPrefix, online, lastPreview, lastMessageAt,
                    unreadCount);
        }

        static DialogEntry fromProtocol(Messages.DialogEntry value) {
            return new DialogEntry(value.peerUuid(), value.peerName(), value.peerPrefix(), value.online(),
                    value.lastPreview(), value.lastMessageAt(), value.unreadCount());
        }
    }

    public record PlayerSearchEntry(String uuid, String name, String prefix, boolean online) {
        public static final StreamCodec<RegistryFriendlyByteBuf, PlayerSearchEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.PLAYER_SEARCH_ENTRY, PlayerSearchEntry::toProtocol, PlayerSearchEntry::fromProtocol
        );

        Messages.PlayerSearchEntry toProtocol() {
            return new Messages.PlayerSearchEntry(uuid, name, prefix, online);
        }

        static PlayerSearchEntry fromProtocol(Messages.PlayerSearchEntry value) {
            return new PlayerSearchEntry(value.uuid(), value.name(), value.prefix(), value.online());
        }
    }

    private Messages.MessengerDialogs toProtocol() {
        return new Messages.MessengerDialogs(dialogs.stream().map(DialogEntry::toProtocol).toList(),
                searchResults.stream().map(PlayerSearchEntry::toProtocol).toList());
    }

    public static MessengerDialogsPayload fromProtocol(Messages.MessengerDialogs value) {
        return new MessengerDialogsPayload(value.dialogs().stream().map(DialogEntry::fromProtocol).toList(),
                value.searchResults().stream().map(PlayerSearchEntry::fromProtocol).toList());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
