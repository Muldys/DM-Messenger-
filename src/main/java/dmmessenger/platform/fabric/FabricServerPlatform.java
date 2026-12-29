package dmmessenger.platform.fabric;

import dmmessenger.platform.ServerPlatform;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

public final class FabricServerPlatform implements ServerPlatform {
    @Override
    public boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> payload) {
        return ServerPlayNetworking.canSend(player, payload);
    }

    @Override
    public void send(ServerPlayer player, CustomPacketPayload payload) {
        ServerPlayNetworking.send(player, payload);
    }
}
