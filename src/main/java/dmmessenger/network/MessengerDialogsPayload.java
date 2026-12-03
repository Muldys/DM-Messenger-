package dmmessenger.network;

import dmmessenger.DMMessenger;
import dmmessenger.protocol.Messages;
import dmmessenger.protocol.V4Codecs;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

import java.util.List;

/**
 * S2C payload delivering the left-hand list of dialogs and player search results.
 */
public record MessengerDialogsPayload(
        List<DialogEntry> dialogs,
        List<PlayerSearchEntry> searchResults
) implements CustomPayload {
    public static final Id<MessengerDialogsPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "messenger_dialogs"));

    public static final PacketCodec<RegistryByteBuf, MessengerDialogsPayload> CODEC = FabricPayloadCodec.bind(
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
        public static final PacketCodec<RegistryByteBuf, DialogEntry> CODEC = FabricPayloadCodec.bind(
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
        public static final PacketCodec<RegistryByteBuf, PlayerSearchEntry> CODEC = FabricPayloadCodec.bind(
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

    private static MessengerDialogsPayload fromProtocol(Messages.MessengerDialogs value) {
        return new MessengerDialogsPayload(value.dialogs().stream().map(DialogEntry::fromProtocol).toList(),
                value.searchResults().stream().map(PlayerSearchEntry::fromProtocol).toList());
    }

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
