package dmmessenger.permissions;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.util.Tristate;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import dmmessenger.config.ConfigSnapshot;

import java.util.function.Supplier;
import java.util.function.Predicate;

public final class PermissionService {
    private final LuckPerms luckPerms;
    private final Supplier<ConfigSnapshot> config;
    private final Predicate<ServerPlayerEntity> permissionsReady;

    public PermissionService(LuckPerms luckPerms, Supplier<ConfigSnapshot> config) {
        this(luckPerms, config, player -> true);
    }

    public PermissionService(LuckPerms luckPerms, Supplier<ConfigSnapshot> config,
                             Predicate<ServerPlayerEntity> permissionsReady) {
        this.luckPerms = luckPerms;
        this.config = config;
        this.permissionsReady = java.util.Objects.requireNonNull(permissionsReady, "permissionsReady");
    }

    public boolean allowed(ServerCommandSource source, String node) {
        ServerPlayerEntity player = source.getPlayer();
        if (player == null) return source.hasPermissionLevel(4);
        return allowed(player, node);
    }

    public boolean allowed(ServerPlayerEntity player, String node) {
        // Forge sends its first command tree before LuckPerms initialises the
        // player capability. Defaults must not grant access during that window.
        if (!permissionsReady.test(player)) return false;
        if (node == null || node.isBlank()) return true;
        var data = luckPerms.getPlayerAdapter(ServerPlayerEntity.class).getPermissionData(player);
        Tristate result = data.checkPermission(node);
        Boolean explicit = result == Tristate.UNDEFINED ? null : result == Tristate.TRUE;
        return PermissionPolicy.allowed(node, explicit, config.get().permissionDefaults());
    }

    public String prefix(ServerPlayerEntity player) {
        if (!permissionsReady.test(player)) return "";
        String value = luckPerms.getPlayerAdapter(ServerPlayerEntity.class)
                .getMetaData(player).getPrefix();
        return value != null ? value : "";
    }

    public String suffix(ServerPlayerEntity player) {
        if (!permissionsReady.test(player)) return "";
        String value = luckPerms.getPlayerAdapter(ServerPlayerEntity.class)
                .getMetaData(player).getSuffix();
        return value != null ? value : "";
    }
}
