package dmmessenger.platform;

import dmmessenger.network.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

/** Loader-specific packet transport for the shared Minecraft server adapter. */
public interface ServerPlatform {
    /** Run loader-specific moderation before routing a custom-payload chat submission. Null vetoes it. */
    default net.minecraft.network.chat.Component prepareChat(ServerPlayer player, String text) {
        return net.minecraft.network.chat.Component.literal(text);
    }
    /** Legacy native decorators may complete asynchronously; never join their future on the server thread. */
    default java.util.concurrent.CompletableFuture<net.minecraft.network.chat.Component> prepareChatAsync(ServerPlayer player, String text) {
        return java.util.concurrent.CompletableFuture.completedFuture(prepareChat(player, text));
    }
    /** Whether the loader has finished attaching the player's permission context. */
    default boolean permissionsReady(ServerPlayer player) { return true; }

    boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> payload);
    void send(ServerPlayer player, CustomPacketPayload payload);
}
