package dmmessenger.forge;

import dmmessenger.config.ConfigPaths;
import dmmessenger.server.ServerController;
import net.minecraft.commands.Commands;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.listener.Priority;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.ChannelListManager;

public final class ForgeServerBootstrap {
    private final ServerController controller = new ServerController();
    private final ForgeServerPlatform platform = new ForgeServerPlatform();

    public ForgeServerBootstrap() {
        ServerStartedEvent.BUS.addListener(this::started);
        ServerStoppingEvent.BUS.addListener(this::stopping);
        RegisterCommandsEvent.BUS.addListener(this::commands);
        TickEvent.ServerTickEvent.Post.BUS.addListener(this::tick);
        ServerChatEvent.BUS.addListener(this::chat);
        // Establish the DM permission session after other player lifecycle hooks.
        PlayerEvent.PlayerLoggedInEvent.BUS.addListener(Priority.LOWEST, this::joined);
        PlayerEvent.Clone.BUS.addListener(Priority.LOWEST, this::cloned);
        PlayerEvent.PlayerLoggedOutEvent.BUS.addListener(this::disconnected);
    }

    private void started(ServerStartedEvent event) {
        if (!event.getServer().isDedicatedServer()) return;
        if (!ModList.isLoaded("luckperms"))
            throw new IllegalStateException("DM Messenger requires server LuckPerms for Forge 26.3");
        if (!controller.start(event.getServer(), ConfigPaths.serverDirectory(FMLPaths.CONFIGDIR.get()), platform)) return;
        ForgeNetwork.activateServer(controller);
    }

    private void stopping(ServerStoppingEvent event) {
        if (!event.getServer().isDedicatedServer()) return;
        ForgeNetwork.deactivateServer();
        try { controller.stop(); } finally { platform.clearPermissions(); }
    }

    private void commands(RegisterCommandsEvent event) {
        if (event.getCommandSelection() == Commands.CommandSelection.DEDICATED)
            controller.registerCommands(event.getDispatcher());
    }

    private void tick(TickEvent.ServerTickEvent.Post event) {
        if (event.server().isDedicatedServer()) controller.tick();
    }

    private boolean chat(ServerChatEvent event) {
        return !controller.onChat(event.getPlayer(), event.getRawText());
    }

    private void joined(PlayerEvent.PlayerLoggedInEvent event) {
        if (controller.runtime() == null || !(event.getEntity() instanceof ServerPlayer player)
                || player.hasDisconnected()) return;
        platform.permissionsReadyAfterLogin(player);
        // Rebuild commands now that the player's permission session is ready.
        player.level().getServer().getCommands().sendCommands(player);
        // Forge skips its configuration handshake for Fabric and vanilla clients.
        ChannelListManager.addChannels(player.connection.getConnection());
        controller.join(player);
    }

    private void disconnected(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) platform.permissionsDisconnected(player);
        controller.disconnect(event.getEntity().getUUID());
    }

    private void cloned(PlayerEvent.Clone event) {
        if (controller.runtime() != null && event.getOriginal() instanceof ServerPlayer original
                && event.getEntity() instanceof ServerPlayer replacement)
            platform.permissionsCloned(original, replacement);
    }
}
