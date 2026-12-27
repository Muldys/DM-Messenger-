package dmmessenger.paper;

import dmmessenger.config.LiveVoiceConfigLoader;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.plasmo.PlasmoPackets;
import dmmessenger.voice.plasmo.PlasmoVoiceServer;
import dmmessenger.voice.simple.SimpleVoicePackets;
import dmmessenger.voice.simple.SimpleVoiceServer;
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
    private record Outbound(UUID playerId, UUID sessionId, String channel, byte[] payload, long expiresAt) {
        Outbound(UUID playerId, UUID sessionId, String channel, byte[] payload) {
            this(playerId, sessionId, channel, payload, System.nanoTime() + 10_000_000_000L);
        }
    }
    private final ArrayBlockingQueue<Outbound> outbox = new ArrayBlockingQueue<>(512);
    private final DeferredVoiceHandshake handshakes = new DeferredVoiceHandshake();
    private final AtomicLong dropped = new AtomicLong();
    private PlasmoVoiceServer server;
    private SimpleVoiceServer simple;
    private PaperCalls calls;
    private BukkitTask tickTask;
    private String state = "disabled";
    private int tick;

    PaperLiveVoice(PaperRuntime runtime) {
        this.runtime = runtime;
        try {
            var options = LiveVoiceConfigLoader.load(runtime.directory);
            var simpleOptions = LiveVoiceConfigLoader.loadSimple(runtime.directory);
            if (!options.enabled()) return;
            if (Bukkit.getPluginManager().isPluginEnabled("PlasmoVoice"))
                throw new IllegalStateException("A separate PlasmoVoice server is already installed");
            if (simpleOptions.enabled() && (Bukkit.getPluginManager().isPluginEnabled("voicechat")
                    || Bukkit.getPluginManager().isPluginEnabled("SimpleVoiceChat")))
                throw new IllegalStateException("A separate Simple Voice Chat server is already installed");
            // Stable and independent of the database selected by the administrator.
            UUID serverId = UUID.nameUUIDFromBytes(("dm-live-voice:" + runtime.directory).getBytes(StandardCharsets.UTF_8));
            var hub = new LiveVoiceHub(options.maxDistance(), true);
            server = new PlasmoVoiceServer(options, serverId,
                    packet -> enqueue(new Outbound(packet.playerId(), packet.sessionId(), PlasmoPackets.CHANNEL, packet.payload())),
                    runtime.plugin.getLogger()::info, hub);
            if (simpleOptions.enabled()) simple = new SimpleVoiceServer(simpleOptions.transport(), hub,
                    packet -> enqueue(new Outbound(packet.playerId(), packet.sessionId(), packet.channel(), packet.payload())),
                    runtime.plugin.getLogger()::info);
            calls = new PaperCalls(runtime, hub, (player, session) -> server != null && server.connectedSession(player, session));
            var messenger = runtime.plugin.getServer().getMessenger();
            messenger.registerIncomingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL, this);
            messenger.registerIncomingPluginChannel(runtime.plugin, PlasmoPackets.FLAG_CHANNEL, this);
            messenger.registerOutgoingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL);
            if (simple != null) {
                for (String channel : SimpleVoiceServer.INCOMING) messenger.registerIncomingPluginChannel(runtime.plugin, channel, this);
                for (String channel : SimpleVoiceServer.OUTGOING) messenger.registerOutgoingPluginChannel(runtime.plugin, channel);
            }
            Bukkit.getPluginManager().registerEvents(this, runtime.plugin);
            tickTask = Bukkit.getScheduler().runTaskTimer(runtime.plugin, this::tick, 1, 1);
            state = "Plasmo 2.2.2, UDP " + options.bindHost() + ":" + options.port();
            if (simple != null) state += "; Simple Voice Chat " + SimpleVoicePackets.VERSION + ", UDP " + simpleOptions.transport().port();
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
                + (simple == null ? "" : "; simple_connected=" + simple.connectedPlayers())
                + "; dropped=" + (dropped.get() + server.droppedPackets() + (simple == null ? 0 : simple.droppedPackets())));
    }

    private void enqueue(Outbound packet) { if (!outbox.offer(packet)) dropped.incrementAndGet(); }

    boolean callsAvailable() { return calls != null && server != null; }
    void callAction(Player player, dmmessenger.protocol.CallMessages.CallAction action) { if (calls != null) calls.handle(player, action); }
    void callReady(Player player) { if (calls != null) calls.ready(player); }
    void groupChanged(long group, dmmessenger.groups.GroupRepository.GroupDetails details) { if (calls != null) calls.groupChanged(group, details); }
    void ignoreChanged(UUID player, UUID target) { if (calls != null) calls.ignoreChanged(player, target); }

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
        if (simple != null) simple.publishPlayers(snapshots.stream()
                .map(player -> new SimpleVoiceServer.Player(player.session(), player.name())).toList());
        if (calls != null) calls.tick(snapshots);
        if (simple != null) handshakes.drain(tick, (id, connection) -> connection instanceof Player player
                        && runtime.current(player) && sessions.containsKey(id)
                        && player.getListeningPluginChannels().contains(SimpleVoicePackets.SECRET),
                request -> simple.receiveTcp(request.playerId(), sessions.get(request.playerId()),
                        SimpleVoicePackets.REQUEST_SECRET, request.payload()));
        if (tick % 40 == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                UUID id = player.getUniqueId();
                if (sessions.containsKey(id) && tick - joined.get(id) < 400 && supports(player))
                    server.requestPlayerInfo(id, sessions.get(id));
            }
        }
        int queued = Math.min(128, outbox.size());
        for (int count = 0; count < queued; count++) {
            var packet = outbox.poll();
            if (packet == null) break;
            if (!packet.sessionId().equals(sessions.get(packet.playerId()))) continue;
            Player player = Bukkit.getPlayer(packet.playerId());
            if (!runtime.current(player)) continue;
            if (!player.getListeningPluginChannels().contains(packet.channel())) {
                if (System.nanoTime() < packet.expiresAt()) enqueue(packet);
                else dropped.incrementAndGet();
                continue;
            }
            player.sendPluginMessage(runtime.plugin, packet.channel(), packet.payload());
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
        handshakes.remove(id);
        if (server != null && session != null) server.forgetPlayer(id, session);
        if (simple != null && session != null) simple.forgetPlayer(id, session);
    }

    @Override public void onPluginMessageReceived(String channel, Player player, byte[] payload) {
        if (server == null) return;
        if (simple != null && channel.equals(SimpleVoicePackets.REQUEST_SECRET)) {
            handshakes.offer(player.getUniqueId(), player, payload, tick);
            return;
        }
        if (!runtime.current(player)) return;
        UUID id = player.getUniqueId();
        UUID session = sessions.get(id);
        if (session == null) { tick(); session = sessions.get(id); }
        if (session == null) return;
        if (channel.equals(PlasmoPackets.CHANNEL)) server.receiveTcp(id, session, payload);
        else if (channel.equals(PlasmoPackets.FLAG_CHANNEL)) server.requestPlayerInfo(id, session);
        else if (simple != null && SimpleVoiceServer.INCOMING.contains(channel)) simple.receiveTcp(id, session, channel, payload);
    }

    @Override public void close() {
        if (tickTask != null) { tickTask.cancel(); tickTask = null; }
        if (calls != null) { calls.close(); calls = null; }
        HandlerList.unregisterAll(this);
        var messenger = runtime.plugin.getServer().getMessenger();
        messenger.unregisterIncomingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL, this);
        messenger.unregisterIncomingPluginChannel(runtime.plugin, PlasmoPackets.FLAG_CHANNEL, this);
        messenger.unregisterOutgoingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL);
        for (String channel : SimpleVoiceServer.INCOMING) messenger.unregisterIncomingPluginChannel(runtime.plugin, channel, this);
        for (String channel : SimpleVoiceServer.OUTGOING) messenger.unregisterOutgoingPluginChannel(runtime.plugin, channel);
        if (simple != null) { simple.close(); simple = null; }
        if (server != null) { server.close(); server = null; }
        outbox.clear(); handshakes.clear(); sessions.clear(); joined.clear();
    }
}
