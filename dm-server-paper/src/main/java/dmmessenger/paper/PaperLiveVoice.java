package dmmessenger.paper;

import dmmessenger.config.LiveVoiceConfigLoader;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.plasmo.PlasmoPackets;
import dmmessenger.voice.plasmo.PlasmoVoiceServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

/** Game-thread snapshots and a bounded TCP outbox separate Bukkit from the UDP worker. */
final class PaperLiveVoice implements Listener, PluginMessageListener, AutoCloseable {
    private final PaperRuntime runtime;
    private final Map<UUID, UUID> sessions = new HashMap<>();
    private final Map<UUID, Integer> joined = new HashMap<>();
    private final ArrayBlockingQueue<PlasmoVoiceServer.Outbound> outbox = new ArrayBlockingQueue<>(512);
    private final AtomicLong dropped = new AtomicLong();
    private PlasmoVoiceServer server;
    private BukkitTask tickTask;
    private String state = "disabled";
    private int tick;

    PaperLiveVoice(PaperRuntime runtime) {
        this.runtime = runtime;
        try {
            var options = LiveVoiceConfigLoader.load(runtime.directory);
            if (!options.enabled()) return;
            if (Bukkit.getPluginManager().isPluginEnabled("PlasmoVoice"))
                throw new IllegalStateException("A separate PlasmoVoice server is already installed");
            // Stable and independent of the database selected by the administrator.
            UUID serverId = UUID.nameUUIDFromBytes(("dm-live-voice:" + runtime.directory).getBytes(StandardCharsets.UTF_8));
            server = new PlasmoVoiceServer(options, serverId,
                    packet -> { if (!outbox.offer(packet)) dropped.incrementAndGet(); }, runtime.plugin.getLogger()::info);
            var messenger = runtime.plugin.getServer().getMessenger();
            messenger.registerIncomingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL, this);
            messenger.registerIncomingPluginChannel(runtime.plugin, PlasmoPackets.FLAG_CHANNEL, this);
            messenger.registerOutgoingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL);
            Bukkit.getPluginManager().registerEvents(this, runtime.plugin);
            tickTask = Bukkit.getScheduler().runTaskTimer(runtime.plugin, this::tick, 1, 1);
            state = "Plasmo 2.2.2, UDP " + options.bindHost() + ":" + options.port();
            runtime.plugin.getLogger().info("DM live voice: " + state);
        } catch (Exception | LinkageError error) {
            close();
            state = "unavailable (" + error.getClass().getSimpleName() + ")";
            runtime.plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "DM live voice unavailable; messenger and Minecraft remain active. Check live-voice.yml and UDP port.", error);
        }
    }

    String status() {
        return state + (server == null ? "" : "; connected=" + server.connectedPlayers()
                + "; dropped=" + (dropped.get() + server.droppedPackets()));
    }

    private void tick() {
        if (server == null) return;
        tick++;
        var online = new HashSet<UUID>();
        var snapshots = new ArrayList<PlasmoVoiceServer.Player>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!runtime.current(player)) continue;
            UUID id = player.getUniqueId();
            online.add(id);
            UUID sessionId = sessions.computeIfAbsent(id, ignored -> { joined.put(id, tick); return UUID.randomUUID(); });
            var position = player.getLocation();
            boolean muted = runtime.activeMute(id) != null && !runtime.allowed(player, "dmmessenger.mute.bypass");
            snapshots.add(new PlasmoVoiceServer.Player(new LiveVoiceSession(id, sessionId,
                    player.getWorld().getKey().asString(), position.getX(), position.getY(), position.getZ(),
                    runtime.allowed(player, "dmmessenger.voice.send"), runtime.allowed(player, "dmmessenger.voice.receive"),
                    muted, false), player.getName()));
        }
        sessions.keySet().retainAll(online);
        joined.keySet().retainAll(online);
        server.publishPlayers(snapshots);
        if (tick % 40 == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                UUID id = player.getUniqueId();
                if (sessions.containsKey(id) && tick - joined.get(id) < 400 && supports(player))
                    server.requestPlayerInfo(id, sessions.get(id));
            }
        }
        for (int count = 0; count < 128; count++) {
            var packet = outbox.poll();
            if (packet == null) break;
            if (!packet.sessionId().equals(sessions.get(packet.playerId()))) continue;
            Player player = Bukkit.getPlayer(packet.playerId());
            if (runtime.current(player)) player.sendPluginMessage(runtime.plugin, PlasmoPackets.CHANNEL, packet.payload());
        }
    }

    private boolean supports(Player player) {
        return player.getListeningPluginChannels().contains(PlasmoPackets.CHANNEL)
                || player.getListeningPluginChannels().contains(PlasmoPackets.FLAG_CHANNEL);
    }

    @EventHandler public void channel(PlayerRegisterChannelEvent event) {
        if (server == null || !(event.getChannel().equals(PlasmoPackets.CHANNEL)
                || event.getChannel().equals(PlasmoPackets.FLAG_CHANNEL))) return;
        UUID id = event.getPlayer().getUniqueId();
        UUID session = sessions.get(id);
        if (session != null) server.requestPlayerInfo(id, session);
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        UUID session = sessions.remove(id);
        joined.remove(id);
        if (server != null && session != null) server.forgetPlayer(id, session);
    }

    @Override public void onPluginMessageReceived(String channel, Player player, byte[] payload) {
        if (server == null || !runtime.current(player)) return;
        UUID id = player.getUniqueId();
        UUID session = sessions.get(id);
        if (session == null) return;
        if (channel.equals(PlasmoPackets.CHANNEL)) server.receiveTcp(id, session, payload);
        else if (channel.equals(PlasmoPackets.FLAG_CHANNEL)) server.requestPlayerInfo(id, session);
    }

    @Override public void close() {
        if (tickTask != null) { tickTask.cancel(); tickTask = null; }
        HandlerList.unregisterAll(this);
        var messenger = runtime.plugin.getServer().getMessenger();
        messenger.unregisterIncomingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL, this);
        messenger.unregisterIncomingPluginChannel(runtime.plugin, PlasmoPackets.FLAG_CHANNEL, this);
        messenger.unregisterOutgoingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL);
        if (server != null) { server.close(); server = null; }
        outbox.clear(); sessions.clear(); joined.clear();
    }
}
