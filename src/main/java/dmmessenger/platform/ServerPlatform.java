package dmmessenger.platform;

import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;

/** Loader-specific packet transport for the shared Minecraft server adapter. */
public interface ServerPlatform {
    /** Whether the loader has finished attaching the player's permission context. */
    default boolean permissionsReady(ServerPlayerEntity player) { return true; }

    boolean canSend(ServerPlayerEntity player, CustomPayload.Id<?> payload);
    void send(ServerPlayerEntity player, CustomPayload payload);
}
