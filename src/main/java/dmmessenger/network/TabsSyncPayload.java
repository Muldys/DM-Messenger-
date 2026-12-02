package dmmessenger.network;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import dmmessenger.DMMessenger;

import java.util.List;

/**
 * S2C payload synchronizing the list of chat tabs available to the player.
 */
public record TabsSyncPayload(List<TabEntry> tabs) implements CustomPayload {
    public static final Id<TabsSyncPayload> ID = new Id<>(Identifier.of(DMMessenger.MOD_ID, "tabs_sync"));

    public record TabEntry(String id, String displayName, String defaultChannel, boolean unreadCounter, int chatColor) {
        public TabEntry(String id, String displayName, String defaultChannel, boolean unreadCounter) {
            this(id, displayName, defaultChannel, unreadCounter, dmmessenger.groups.GroupAppearance.DEFAULT_COLOR);
        }
        public static final PacketCodec<RegistryByteBuf, TabEntry> CODEC = PacketCodec.tuple(
                PacketCodecs.STRING, TabEntry::id,
                PacketCodecs.STRING, TabEntry::displayName,
                PacketCodecs.STRING, TabEntry::defaultChannel,
                PacketCodecs.BOOL, TabEntry::unreadCounter,
                PacketCodecs.INTEGER, TabEntry::chatColor,
                TabEntry::new
        );
    }

    public static final PacketCodec<RegistryByteBuf, TabsSyncPayload> CODEC = PacketCodec.tuple(
            TabEntry.CODEC.collect(PacketCodecs.toList()), TabsSyncPayload::tabs,
            TabsSyncPayload::new
    );

    @Override
    public Id<? extends CustomPayload> getId() {
        return ID;
    }
}
