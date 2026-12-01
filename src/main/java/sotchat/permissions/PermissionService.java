package sotchat.permissions;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.util.Tristate;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import sotchat.config.ConfigSnapshot;

import java.util.function.Supplier;

public final class PermissionService {
    private final LuckPerms luckPerms;
    private final Supplier<ConfigSnapshot> config;

    public PermissionService(LuckPerms luckPerms, Supplier<ConfigSnapshot> config) {
        this.luckPerms = luckPerms;
        this.config = config;
    }

    public boolean allowed(ServerCommandSource source, String node) {
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) return source.hasPermissionLevel(4);
        return allowed(player, node);
    }

    public boolean allowed(ServerPlayerEntity player, String node) {
        if (node == null || node.isBlank()) return true;
        var data = luckPerms.getPlayerAdapter(ServerPlayerEntity.class).getPermissionData(player);
        Tristate result = data.checkPermission(node);
        String legacyNode = node.startsWith("dm_messenger.")
                ? "sotchat." + node.substring("dm_messenger.".length()) : node;
        if (result == Tristate.UNDEFINED && !legacyNode.equals(node)) {
            result = data.checkPermission(legacyNode);
        }
        return switch (result) {
            case TRUE -> true;
            case FALSE -> false;
            case UNDEFINED -> config.get().permissionDefaults().getOrDefault(node,
                    config.get().permissionDefaults().getOrDefault(legacyNode, false));
        };
    }

    public String prefix(ServerPlayerEntity player) {
        String value = luckPerms.getPlayerAdapter(ServerPlayerEntity.class)
                .getMetaData(player).getPrefix();
        return value != null ? value : "";
    }

    public String suffix(ServerPlayerEntity player) {
        String value = luckPerms.getPlayerAdapter(ServerPlayerEntity.class)
                .getMetaData(player).getSuffix();
        return value != null ? value : "";
    }
}
