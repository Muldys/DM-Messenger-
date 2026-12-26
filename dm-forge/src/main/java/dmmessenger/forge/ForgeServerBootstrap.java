package dmmessenger.forge;

import dmmessenger.config.ConfigPaths;
import dmmessenger.server.ServerController;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.ChannelListManager;

public final class ForgeServerBootstrap {
    private final ServerController controller = new ServerController();
    private final ForgeServerPlatform platform = new ForgeServerPlatform();

    public ForgeServerBootstrap() {
        var events = MinecraftForge.EVENT_BUS;
        events.addListener(this::started);
        events.addListener(this::stopping);
        events.addListener(this::commands);
        events.addListener(this::tick);
        events.addListener(this::chat);
        // LuckPerms initialises on HIGHEST login and copies on NORMAL clone.
        events.addListener(EventPriority.LOWEST, this::joined);
        events.addListener(EventPriority.LOWEST, this::cloned);
        events.addListener(this::disconnected);
    }

    private void started(ServerStartedEvent event) {
        if (!event.getServer().isDedicated()) return;
        if (!ModList.get().isLoaded("luckperms"))
            throw new IllegalStateException("DM Messenger requires server LuckPerms for Forge 1.21.1");
        if (!controller.start(event.getServer(), ConfigPaths.serverDirectory(FMLPaths.CONFIGDIR.get()), platform)) return;
        ForgeNetwork.activateServer(controller);
    }

    private void stopping(ServerStoppingEvent event) {
        if (!event.getServer().isDedicated()) return;
        ForgeNetwork.deactivateServer();
        try { controller.stop(); } finally { platform.clearPermissions(); }
    }

    private void commands(RegisterCommandsEvent event) {
        if (event.getCommandSelection() == CommandManager.RegistrationEnvironment.DEDICATED)
            controller.registerCommands(event.getDispatcher());
    }

    private void tick(TickEvent.ServerTickEvent.Post event) {
        if (event.getServer().isDedicated()) controller.tick();
    }

    private void chat(ServerChatEvent event) {
        if (!controller.onChat(event.getPlayer(), event.getRawText())) event.setCanceled(true);
    }

    private void joined(PlayerEvent.PlayerLoggedInEvent event) {
        if (controller.runtime() == null || !(event.getEntity() instanceof ServerPlayerEntity player)
                || player.isDisconnected()) return;
        platform.permissionsReadyAfterLogin(player);
        // The pre-login tree omitted DM commands while the LP capability was
        // unavailable. Rebuild it with the player's actual permissions now.
        player.getServer().getCommandManager().sendCommandTree(player);
        // Forge skips its configuration handshake for Fabric and vanilla clients.
        ChannelListManager.addChannels(player.networkHandler.getConnection());
        controller.join(player);
    }

    private void disconnected(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayerEntity player) platform.permissionsDisconnected(player);
        controller.disconnect(event.getEntity().getUuid());
    }

    private void cloned(PlayerEvent.Clone event) {
        if (controller.runtime() != null && event.getOriginal() instanceof ServerPlayerEntity original
                && event.getEntity() instanceof ServerPlayerEntity replacement)
            platform.permissionsCloned(original, replacement);
    }
}
