package dmmessenger.platform;

import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** Loader-specific packet transport for the shared Minecraft server adapter. */
public interface ServerPlatform {
    /** Whether the loader has finished attaching the player's permission context. */
    default boolean permissionsReady(ServerPlayer player) { return true; }

    boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> payload);
    void send(ServerPlayer player, CustomPacketPayload payload);
}
