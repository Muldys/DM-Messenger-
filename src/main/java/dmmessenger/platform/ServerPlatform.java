package dmmessenger.platform;

import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;

/** Loader-specific packet transport for the shared Minecraft server adapter. */
public interface ServerPlatform {
    boolean canSend(ServerPlayerEntity player, CustomPayload.Id<?> payload);
    void send(ServerPlayerEntity player, CustomPayload payload);
}
