package dmmessenger.platform.fabric;

import dmmessenger.platform.ServerPlatform;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;

public final class FabricServerPlatform implements ServerPlatform {
    @Override
    public boolean canSend(ServerPlayerEntity player, CustomPayload.Id<?> payload) {
        return ServerPlayNetworking.canSend(player, payload);
    }

    @Override
    public void send(ServerPlayerEntity player, CustomPayload payload) {
        ServerPlayNetworking.send(player, payload);
    }
}
