package dmmessenger.forge;

import dmmessenger.platform.ServerPlatform;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ForgeServerPlatform implements ServerPlatform {
    @Override public net.minecraft.network.chat.Component prepareChat(ServerPlayer player, String text) {
        return net.minecraftforge.common.ForgeHooks.onServerChatSubmittedEvent(player,
                net.minecraft.network.chat.Component.literal(text));
    }
    private final Map<UUID, ServerPlayer> permissionPlayers = new ConcurrentHashMap<>();

    @Override
    public boolean permissionsReady(ServerPlayer player) {
        return permissionPlayers.get(player.getUUID()) == player;
    }

    void permissionsReadyAfterLogin(ServerPlayer player) {
        permissionPlayers.put(player.getUUID(), player);
    }

    void permissionsCloned(ServerPlayer original, ServerPlayer replacement) {
        permissionPlayers.replace(original.getUUID(), original, replacement);
    }

    void permissionsDisconnected(ServerPlayer player) {
        permissionPlayers.remove(player.getUUID(), player);
    }

    void clearPermissions() { permissionPlayers.clear(); }

    @Override
    public boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> payload) {
        return ForgeNetwork.canSend(player.connection.getConnection(), payload);
    }

    @Override
    public void send(ServerPlayer player, CustomPacketPayload payload) {
        ForgeNetwork.sendToPlayer(player, payload);
    }
}
