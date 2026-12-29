package dmmessenger.paper;

import dmmessenger.config.LiveVoiceConfigLoader;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.plasmo.PlasmoPackets;
import dmmessenger.voice.plasmo.PlasmoVoiceServer;
import dmmessenger.voice.simple.SimpleVoicePackets;
import dmmessenger.voice.simple.SimpleVoiceServer;
import dmmessenger.voice.group.VoiceGroupControl;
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
    private PaperVoiceGroups voiceGroups;
    private final ArrayBlockingQueue<VoiceGroupControl.Request> groupRequests = new ArrayBlockingQueue<>(256);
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
                    packet -> enqueue(new Outbound(packet.playerId(), packet.sessionId(), packet.channel(), packet.payload())),
                    runtime.plugin.getLogger()::info, hub);
            if (simpleOptions.enabled()) simple = new SimpleVoiceServer(simpleOptions.transport(), hub,
                    packet -> enqueue(new Outbound(packet.playerId(), packet.sessionId(), packet.channel(), packet.payload())),
                    runtime.plugin.getLogger()::info);
            calls = new PaperCalls(runtime, hub, this::voiceReady);
            voiceGroups = new PaperVoiceGroups(new PaperVoiceGroups.Context() {
                public dmmessenger.groups.GroupRepository groups() { return runtime.groups(); }
                public dmmessenger.security.RequestGuard guard() { return runtime.guard(); }
                public dmmessenger.config.SecurityOptions security() { return runtime.config().security(); }
                public Player player(UUID id, UUID session) {
                    Player player = Bukkit.getPlayer(id);
                    return runtime.current(player) && session.equals(sessions.get(id)) ? player : null;
                }
                public boolean nativeClient(Player player) { return !runtime.callCapability(player.getUniqueId())
                        && voiceReady(player.getUniqueId(), sessions.get(player.getUniqueId())); }
                public boolean allowed(Player player, String permission) { return runtime.allowed(player, permission); }
                public void execute(Runnable action) { runtime.execute(action); }
                public void notice(Player player, String message) { runtime.notice(player, message); }
                public void groupChanged(long group, dmmessenger.groups.GroupRepository.GroupDetails details) { runtime.groupChanged(group, details); }
                public void syncTabs(UUID player) { runtime.syncTabs(player); }
                public dmmessenger.voice.call.VoiceConversation activeGroup(UUID player, UUID session) { return calls.activeGroup(player, session); }
                public UUID audioScope(UUID conversation) { return hub.audioScope(conversation); }
                public Map<Long, VoiceGroupControl.Group> nativeGroups() { return calls.nativeGroups(); }
                public dmmessenger.voice.call.CallSessionService.Result join(Player player, UUID session, dmmessenger.groups.GroupRepository.GroupDetails group) {
                    return calls.joinExternalGroup(player, session, group);
                }
                public dmmessenger.voice.call.CallSessionService.Result leave(Player player, UUID session) { return calls.leaveExternalGroup(player, session); }
                public void publish(UUID player, UUID session, VoiceGroupControl.Snapshot snapshot) {
                    if (runtime.callCapability(player)) return;
                    if (server != null && server.connectedSession(player, session)) server.publishGroups(player, session, snapshot);
                    if (simple != null && simple.connectedSession(player, session)) simple.publishGroups(player, session, snapshot);
                }
            });
            server.setGroupRequests(request -> { if (!groupRequests.offer(request)) dropped.incrementAndGet(); });
            if (simple != null) simple.setGroupRequests(request -> { if (!groupRequests.offer(request)) dropped.incrementAndGet(); });
            var messenger = runtime.plugin.getServer().getMessenger();
            messenger.registerIncomingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL, this);
            messenger.registerIncomingPluginChannel(runtime.plugin, PlasmoPackets.FLAG_CHANNEL, this);
            messenger.registerOutgoingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL);
            for (String channel : PlasmoVoiceServer.INCOMING_GROUP_CHANNELS) messenger.registerIncomingPluginChannel(runtime.plugin, channel, this);
            for (String channel : PlasmoVoiceServer.OUTGOING_GROUP_CHANNELS) messenger.registerOutgoingPluginChannel(runtime.plugin, channel);
            if (simple != null) {
                for (String channel : SimpleVoiceServer.INCOMING) messenger.registerIncomingPluginChannel(runtime.plugin, channel, this);
                for (String channel : SimpleVoiceServer.OUTGOING) messenger.registerOutgoingPluginChannel(runtime.plugin, channel);
            }
            Bukkit.getPluginManager().registerEvents(this, runtime.plugin);
            tickTask = Bukkit.getScheduler().runTaskTimer(runtime.plugin, this::tick, 1, 1);
            state = "Plasmo " + PlasmoPackets.CLIENT_VERSION + " (MC " + PlasmoPackets.MINECRAFT_VERSION
                    + "), UDP " + options.bindHost() + ":" + options.port();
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
    boolean groupCommand(Player player, String[] args) {
        UUID session = sessions.get(player.getUniqueId());
        return voiceGroups != null && session != null && voiceGroups.command(player, session, args);
    }
    void callAction(Player player, dmmessenger.protocol.CallMessages.CallAction action) { if (calls != null) calls.handle(player, action); }
    void callReady(Player player) { if (calls != null) calls.ready(player); }
    void groupChanged(long group, dmmessenger.groups.GroupRepository.GroupDetails details) {
        if (calls != null) calls.groupChanged(group, details);
        if (voiceGroups != null) voiceGroups.groupChanged(group, details);
    }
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
        if (voiceGroups != null) {
            for (int i = 0; i < 32; i++) {
                var request = groupRequests.poll(); if (request == null) break; voiceGroups.handle(request);
            }
            voiceGroups.tick(sessions);
        }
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

    private boolean voiceReady(UUID player, UUID session) {
        return session != null && (server != null && server.connectedSession(player, session)
                || simple != null && simple.connectedSession(player, session));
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
        else if (PlasmoVoiceServer.INCOMING_GROUP_CHANNELS.contains(channel)) server.receiveGroupTcp(id, session, channel, payload);
        else if (simple != null && SimpleVoiceServer.INCOMING.contains(channel)) simple.receiveTcp(id, session, channel, payload);
    }

    @Override public void close() {
        if (tickTask != null) { tickTask.cancel(); tickTask = null; }
        if (voiceGroups != null) { voiceGroups.close(); voiceGroups = null; }
        if (calls != null) { calls.close(); calls = null; }
        HandlerList.unregisterAll(this);
        var messenger = runtime.plugin.getServer().getMessenger();
        messenger.unregisterIncomingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL, this);
        messenger.unregisterIncomingPluginChannel(runtime.plugin, PlasmoPackets.FLAG_CHANNEL, this);
        messenger.unregisterOutgoingPluginChannel(runtime.plugin, PlasmoPackets.CHANNEL);
        for (String channel : PlasmoVoiceServer.INCOMING_GROUP_CHANNELS) messenger.unregisterIncomingPluginChannel(runtime.plugin, channel, this);
        for (String channel : PlasmoVoiceServer.OUTGOING_GROUP_CHANNELS) messenger.unregisterOutgoingPluginChannel(runtime.plugin, channel);
        for (String channel : SimpleVoiceServer.INCOMING) messenger.unregisterIncomingPluginChannel(runtime.plugin, channel, this);
        for (String channel : SimpleVoiceServer.OUTGOING) messenger.unregisterOutgoingPluginChannel(runtime.plugin, channel);
        if (simple != null) { simple.close(); simple = null; }
        if (server != null) { server.close(); server = null; }
        outbox.clear(); handshakes.clear(); groupRequests.clear(); sessions.clear(); joined.clear();
    }
}
