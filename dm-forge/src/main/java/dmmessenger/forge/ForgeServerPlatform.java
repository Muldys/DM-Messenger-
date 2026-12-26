package dmmessenger.forge;

import dmmessenger.platform.ServerPlatform;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ForgeServerPlatform implements ServerPlatform {
    private final Map<UUID, ServerPlayerEntity> permissionPlayers = new ConcurrentHashMap<>();

    @Override
    public boolean permissionsReady(ServerPlayerEntity player) {
        return permissionPlayers.get(player.getUuid()) == player;
    }

    void permissionsReadyAfterLogin(ServerPlayerEntity player) {
        permissionPlayers.put(player.getUuid(), player);
    }

    void permissionsCloned(ServerPlayerEntity original, ServerPlayerEntity replacement) {
        permissionPlayers.replace(original.getUuid(), original, replacement);
    }

    void permissionsDisconnected(ServerPlayerEntity player) {
        permissionPlayers.remove(player.getUuid(), player);
    }

    void clearPermissions() { permissionPlayers.clear(); }

    @Override
    public boolean canSend(ServerPlayerEntity player, CustomPayload.Id<?> payload) {
        return ForgeNetwork.canSend(player.networkHandler.getConnection(), payload);
    }

    @Override
    public void send(ServerPlayerEntity player, CustomPayload payload) {
        ForgeNetwork.sendToPlayer(player, payload);
    }
}
