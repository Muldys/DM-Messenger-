package dmmessenger.paper;

import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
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
            chatListener = new PaperChatListener(runtime::connected, runtime::current, runtime::chatSession,
                    (sender, tab, text, viewers) -> {
                        if (tab == null) runtime.chat().handleChatMessage(sender, text, viewers);
                        else if (tab.equals("general:local") || tab.equals("general:global"))
                            runtime.chat().handleGeneralChatMessage(sender, text, tab.equals("general:global"), viewers);
                        else runtime.chat().handleTabChat(sender, tab, text, viewers);
                    }, getLogger()::warning, () -> runtime.config().security().nativeChat());
            runtime.nativeChat((player, action) -> chatListener.submit(player, action.tabId(), action.message()));
            getServer().getPluginManager().registerEvents(this, this);
            getServer().getPluginManager().registerEvents(chatListener, this);
            getServer().getPluginManager().registerEvents(runtime.reportsMenu, this);
            getServer().getScheduler().runTaskTimer(this, () -> {
                runtime.authenticationTick();
                chatListener.drain();
            }, 1, 1);
            getServer().getScheduler().runTaskTimer(this, () -> runtime.refreshPlayerList(), 1, 20);
            var commands = new PaperCommands(runtime);
            for (String name : List.of("dmmessenger", "chatmode", "ac", "msg", "r", "msgt", "ignore",
                    "messenger", "groups", "report", "reports", "myreports", "mute", "unmute", "customnickname",
                    "customprefix", "youtube", "twitch", "genvoicemes", "adminvoicemes")) {
                var command = java.util.Objects.requireNonNull(getCommand(name), name);
                command.setExecutor(commands);
                command.setTabCompleter(commands);
            }
            for (var player : getServer().getOnlinePlayers()) runtime.join(player);
            runtime.startLiveVoice();
            getLogger().info("DM Messenger " + getPluginMeta().getVersion() + " Paper ready; " + runtime.databaseDescription());
        } catch (Throwable error) {
            getLogger().log(java.util.logging.Level.SEVERE,
                    "DM Messenger disabled: startup failed. Minecraft will keep running. "
                            + "Check database.type and the selected database connection/configuration, then restart. "
                            + "No automatic database transfer or fallback was performed.", error);
            getServer().getPluginManager().disablePlugin(this);
            restoreVanillaCommands(getServer().getCommandMap(), this);
        }
    }

    static void restoreVanillaCommands(org.bukkit.command.CommandMap commandMap, org.bukkit.plugin.Plugin owner) {
        var known = commandMap.getKnownCommands();
        var released = new java.util.HashSet<String>();
        var owned = new java.util.HashSet<org.bukkit.command.Command>();
        // Paper's command map forwards to Brigadier: its entry iterator cannot
        // remove, and inherited HashMap.putIfAbsent bypasses that forwarding.
        for (var entry : new java.util.HashMap<>(known).entrySet()) {
            if (!(entry.getValue() instanceof org.bukkit.command.PluginIdentifiableCommand command)
                    || command.getPlugin() != owner) continue;
            owned.add(entry.getValue());
            if (!entry.getKey().contains(":")) released.add(entry.getKey());
            known.remove(entry.getKey(), entry.getValue());
        }
        owned.forEach(command -> command.unregister(commandMap));
        for (String name : released) {
            var vanilla = known.get("minecraft:" + name);
            if (vanilla != null && !known.containsKey(name)) known.put(name, vanilla);
        }
    }

    @EventHandler public void loaded(ServerLoadEvent event) {
        if (event.getType() == ServerLoadEvent.LoadType.STARTUP && getServer().getOnlinePlayers().isEmpty()) {
            chatListener.finishStartupRegistration();
        }
    }

    @EventHandler public void join(PlayerJoinEvent event) { runtime.join(event.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent event) { runtime.quit(event.getPlayer()); }
    @EventHandler public void creatorChannel(PlayerRegisterChannelEvent event) { runtime.creatorChannelRegistered(event.getPlayer(), event.getChannel()); }
    @Override public void onDisable() {
        if (chatListener != null) { chatListener.close(); chatListener = null; }
        if (runtime != null) { runtime.close(); runtime = null; }
    }
}
