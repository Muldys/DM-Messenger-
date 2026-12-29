package dmmessenger.permissions;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.cacheddata.CachedPermissionData;
import net.luckperms.api.util.Tristate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import dmmessenger.config.ConfigSnapshot;

import java.util.function.Supplier;
import java.util.function.Predicate;

public final class PermissionService {
    private final LuckPerms luckPerms;
    private final Supplier<ConfigSnapshot> config;
    private final Predicate<ServerPlayer> permissionsReady;
    private final Predicate<ServerPlayer> communicationAllowed;
    private java.util.function.Function<java.util.UUID, String> customPrefixLookup = ignored -> null;

    public void setCustomPrefixLookup(java.util.function.Function<java.util.UUID, String> lookup) {
        customPrefixLookup = java.util.Objects.requireNonNull(lookup, "lookup");
    }

    public PermissionService(LuckPerms luckPerms, Supplier<ConfigSnapshot> config) {
        this(luckPerms, config, player -> true);
    }

    public PermissionService(LuckPerms luckPerms, Supplier<ConfigSnapshot> config,
                             Predicate<ServerPlayer> permissionsReady) {
        this(luckPerms, config, permissionsReady, player -> true);
    }

    public PermissionService(LuckPerms luckPerms, Supplier<ConfigSnapshot> config,
                             Predicate<ServerPlayer> permissionsReady, Predicate<ServerPlayer> communicationAllowed) {
        this.luckPerms = luckPerms;
        this.config = config;
        this.permissionsReady = java.util.Objects.requireNonNull(permissionsReady, "permissionsReady");
        this.communicationAllowed = java.util.Objects.requireNonNull(communicationAllowed, "communicationAllowed");
    }

    public boolean allowed(CommandSourceStack source, String node) {
        ServerPlayer player = source.getPlayer();
        if (player == null) return source.permissions().hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_OWNER);
        return allowed(player, node);
    }

    public boolean allowed(ServerPlayer player, String node) {
        // Forge sends its first command tree before LuckPerms initialises the
        // player capability. Defaults must not grant access during that window.
        if (!permissionsReady.test(player) || !communicationAllowed.test(player)) return false;
        if (node == null || node.isBlank()) return true;
        var data = luckPerms.getPlayerAdapter(ServerPlayer.class).getPermissionData(player);
        Tristate result = data.checkPermission(node);
        Boolean explicit = result == Tristate.UNDEFINED ? null : result == Tristate.TRUE;
        return PermissionPolicy.allowed(node, explicit, config.get().permissionDefaults());
    }

    public String prefix(ServerPlayer player) {
        if (!permissionsReady.test(player)) return "";
        String value = luckPerms.getPlayerAdapter(ServerPlayer.class)
                .getMetaData(player).getPrefix();
        return dmmessenger.format.FormattingPermissions.prefix(customPrefixLookup.apply(player.getUUID()), value,
                node -> allowed(player, node));
    }

    public String suffix(ServerPlayer player) {
        if (!permissionsReady.test(player)) return "";
        String value = luckPerms.getPlayerAdapter(ServerPlayer.class)
                .getMetaData(player).getSuffix();
        return value != null ? value : "";
    }
}
