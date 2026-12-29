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
 * S2C payload synchronizing the list of chat tabs available to the player.
 */
public record TabsSyncPayload(List<TabEntry> tabs) implements CustomPacketPayload {
    public static final Type<TabsSyncPayload> ID = new Type<>(Identifier.fromNamespaceAndPath(DMMessenger.MOD_ID, "tabs_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, TabsSyncPayload> CODEC = FabricPayloadCodec.bind(
            V4Codecs.TABS_SYNC, TabsSyncPayload::toProtocol, TabsSyncPayload::fromProtocol
    );

    public record TabEntry(String id, String displayName, String defaultChannel, boolean unreadCounter, int chatColor) {
        public TabEntry(String id, String displayName, String defaultChannel, boolean unreadCounter) {
            this(id, displayName, defaultChannel, unreadCounter, dmmessenger.groups.GroupAppearance.DEFAULT_COLOR);
        }

        public static final StreamCodec<RegistryFriendlyByteBuf, TabEntry> CODEC = FabricPayloadCodec.bind(
                V4Codecs.TAB_ENTRY, TabEntry::toProtocol, TabEntry::fromProtocol
        );

        Messages.TabEntry toProtocol() {
            return new Messages.TabEntry(id, displayName, defaultChannel, unreadCounter, chatColor);
        }

        static TabEntry fromProtocol(Messages.TabEntry value) {
            return new TabEntry(value.id(), value.displayName(), value.defaultChannel(), value.unreadCounter(),
                    value.chatColor());
        }
    }

    private Messages.TabsSync toProtocol() {
        return new Messages.TabsSync(tabs.stream().map(TabEntry::toProtocol).toList());
    }

    public static TabsSyncPayload fromProtocol(Messages.TabsSync value) {
        return new TabsSyncPayload(value.tabs().stream().map(TabEntry::fromProtocol).toList());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return ID;
    }
}
