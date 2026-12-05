package dmmessenger.paper;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.List;

/** Paper lifecycle and event bindings; shared services own the communication rules. */
public final class DMMessengerPlugin extends JavaPlugin implements Listener {
    private PaperRuntime runtime;

    @Override public void onEnable() {
        try {
            runtime = new PaperRuntime(this);
            getServer().getPluginManager().registerEvents(this, this);
            getServer().getPluginManager().registerEvents(runtime.reportsMenu, this);
            var commands = new PaperCommands(runtime);
            for (String name : List.of("dmmessenger", "chatmode", "ac", "msg", "r", "msgt", "ignore",
                    "messenger", "groups", "report", "reports", "myreports", "mute", "unmute", "customnickname",
                    "genvoicemes", "adminvoicemes")) {
                var command = java.util.Objects.requireNonNull(getCommand(name), name);
                command.setExecutor(commands);
                command.setTabCompleter(commands);
            }
            for (var player : getServer().getOnlinePlayers()) runtime.join(player);
            getLogger().info("DM Messenger " + getPluginMeta().getVersion() + " Paper alpha ready; SQLite V009");
        } catch (Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE, "Cannot start DM Messenger", error);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void chat(AsyncChatEvent event) {
        // Never access player/world/permissions from Paper's async chat thread.
        event.setCancelled(true);
        var sender = event.getPlayer();
        String text = PlainTextComponentSerializer.plainText().serialize(event.message());
        runtime.execute(() -> { if (runtime.current(sender)) runtime.chat().handleChatMessage(sender.getUniqueId(), text); });
    }

    @EventHandler public void join(PlayerJoinEvent event) { runtime.join(event.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent event) { runtime.quit(event.getPlayer()); }
    @Override public void onDisable() {
        if (runtime != null) { runtime.close(); runtime = null; }
    }
}
