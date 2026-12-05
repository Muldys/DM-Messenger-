package dmmessenger.paper;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.List;

/** Paper lifecycle and event bindings; shared services own the communication rules. */
public final class DMMessengerPlugin extends JavaPlugin implements Listener {
    private PaperRuntime runtime;
    private PaperChatListener chatListener;

    @Override public void onEnable() {
        try {
            runtime = new PaperRuntime(this);
            chatListener = new PaperChatListener(runtime::current, runtime.chat()::handleChatMessage,
                    getLogger()::warning, () -> runtime.config().security().nativeChat());
            getServer().getPluginManager().registerEvents(this, this);
            getServer().getPluginManager().registerEvents(chatListener, this);
            getServer().getPluginManager().registerEvents(runtime.reportsMenu, this);
            getServer().getScheduler().runTaskTimer(this, chatListener::drain, 1, 1);
            var commands = new PaperCommands(runtime);
            for (String name : List.of("dmmessenger", "chatmode", "ac", "msg", "r", "msgt", "ignore",
                    "messenger", "groups", "report", "reports", "myreports", "mute", "unmute", "customnickname",
                    "genvoicemes", "adminvoicemes")) {
                var command = java.util.Objects.requireNonNull(getCommand(name), name);
                command.setExecutor(commands);
                command.setTabCompleter(commands);
            }
            for (var player : getServer().getOnlinePlayers()) runtime.join(player);
            getLogger().info("DM Messenger " + getPluginMeta().getVersion() + " Paper ready; SQLite V010");
        } catch (Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE, "Cannot start DM Messenger", error);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @EventHandler public void loaded(ServerLoadEvent event) {
        if (event.getType() == ServerLoadEvent.LoadType.STARTUP && getServer().getOnlinePlayers().isEmpty()) {
            chatListener.finishStartupRegistration();
        }
    }

    @EventHandler public void join(PlayerJoinEvent event) { runtime.join(event.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent event) { runtime.quit(event.getPlayer()); }
    @Override public void onDisable() {
        if (chatListener != null) { chatListener.close(); chatListener = null; }
        if (runtime != null) { runtime.close(); runtime = null; }
    }
}
