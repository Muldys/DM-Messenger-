package dmmessenger.platform.fabric;

import dmmessenger.platform.ServerPlatform;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import dmmessenger.network.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

public final class FabricServerPlatform implements ServerPlatform {
    @Override
    public java.util.concurrent.CompletableFuture<net.minecraft.network.chat.Component> prepareChatAsync(ServerPlayer player, String text) {
        return player.server.getChatDecorator().decorate(player, net.minecraft.network.chat.Component.literal(text));
    }
    @Override
    public boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> payload) {
        return ServerPlayNetworking.canSend(player, payload.id());
    }

    @Override
    public void send(ServerPlayer player, CustomPacketPayload payload) {
        dmmessenger.network.PayloadRegistry.sendClientbound(payload,
                (id, buffer) -> ServerPlayNetworking.send(player, id, buffer));
    }
}
