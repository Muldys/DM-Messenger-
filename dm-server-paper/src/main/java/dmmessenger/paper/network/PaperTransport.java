package dmmessenger.paper.network;

import dmmessenger.protocol.Messages;
import dmmessenger.protocol.CallMessages;
import dmmessenger.protocol.V5Frames;
import dmmessenger.protocol.V5Protocol;
import dmmessenger.protocol.WireDecodeException;
import dmmessenger.config.SecurityOptions;
import dmmessenger.security.PacketIngressGuard;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerUnregisterChannelEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static dmmessenger.protocol.V5Protocol.CHANNEL;
import static dmmessenger.protocol.V5Protocol.Direction.CLIENT_TO_SERVER;
import static dmmessenger.protocol.V5Protocol.Direction.SERVER_TO_CLIENT;

/** Bridges the server's main thread and Bukkit's play-state plugin messaging. */
public final class PaperTransport implements PluginMessageListener, Listener, AutoCloseable {
    private final JavaPlugin plugin;
    private final Consumer<Player> onReady;
    private final BiConsumer<Player, V5Protocol.Message<?>> onMessage;
    private final Predicate<Player> allowHandshake;
    private final BiPredicate<Player, Integer> allowUploadBytes;
    private final PacketIngressGuard ingress;
    private final Supplier<SecurityOptions> security;
    private final Map<Player, Session> sessions = new IdentityHashMap<>();
    private final V5Frames.Quota quota = new V5Frames.Quota(8 * 1024 * 1024);
    private final V5Frames.Reader handshakes = new V5Frames.Reader(CLIENT_TO_SERVER, quota);
    private final BukkitTask expiry;
    private java.util.function.BooleanSupplier callSupport = () -> false;

    public PaperTransport(JavaPlugin plugin, Consumer<Player> onReady,
                          BiConsumer<Player, V5Protocol.Message<?>> onMessage,
                          Predicate<Player> allowHandshake, BiPredicate<Player, Integer> allowUploadBytes,
                          PacketIngressGuard ingress, Supplier<SecurityOptions> security) {
        this.plugin = plugin;
        this.onReady = onReady;
        this.onMessage = onMessage;
        this.allowHandshake = allowHandshake;
        this.allowUploadBytes = allowUploadBytes;
        this.ingress = ingress;
        this.security = security;
        var server = plugin.getServer();
        server.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        server.getMessenger().registerOutgoingPluginChannel(plugin, dmmessenger.protocol.HudPolicy.CHANNEL);
        server.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, this);
        server.getPluginManager().registerEvents(this, plugin);
        expiry = server.getScheduler().runTaskTimer(plugin, () -> {
            long now = System.nanoTime();
            sessions.values().forEach(session -> session.receiver.expire(now));
        }, 20L, 20L);
    }

    public boolean hasClient(Player player) {
        return sessions.containsKey(player) && listens(player);
    }

    public void sendHudPolicy(Player player, boolean heads) {
        if (hasClient(player) && player.getListeningPluginChannels().contains(dmmessenger.protocol.HudPolicy.CHANNEL))
            player.sendPluginMessage(plugin, dmmessenger.protocol.HudPolicy.CHANNEL, dmmessenger.protocol.HudPolicy.encode(heads));
    }

    public boolean hasClient(UUID playerId) {
        Player player = plugin.getServer().getPlayer(playerId);
        return player != null && hasClient(player);
    }

    public boolean hasCapability(Player player, int capability) {
        Session session = sessions.get(player);
        return session != null && listens(player) && (session.capabilities & capability) != 0;
    }

    public void configureCallSupport(java.util.function.BooleanSupplier supported) {
        callSupport = java.util.Objects.requireNonNull(supported);
    }

    public <T> boolean send(Player player, V5Protocol.Type<T> type, T value) {
        Session session = sessions.get(player);
        if (session == null || type.handshake() || !listens(player)) return false;
        if (type == V5Protocol.VOICE_AVAILABILITY
                && (session.capabilities & V5Protocol.CAP_VOICE_AVAILABILITY) == 0) return false;
        if (type == V5Protocol.CALL_SNAPSHOT && (session.capabilities & V5Protocol.CAP_CALLS) == 0) return false;
        return sendFrame(player, session, type, value);
    }

    public boolean send(Player player, Object message) {
        if (message instanceof Messages.TabsSync value) return send(player, V5Protocol.TABS_SYNC, value);
        if (message instanceof Messages.OpenGroupsGui value) return send(player, V5Protocol.OPEN_GROUPS_GUI, value);
        if (message instanceof Messages.GroupsSnapshot value) return send(player, V5Protocol.GROUPS_SNAPSHOT, value);
        if (message instanceof Messages.GroupDetails value) return send(player, V5Protocol.GROUP_DETAILS, value);
        if (message instanceof Messages.OpenMessenger value) return send(player, V5Protocol.OPEN_MESSENGER, value);
        if (message instanceof Messages.MessengerDialogs value) return send(player, V5Protocol.MESSENGER_DIALOGS, value);
        if (message instanceof Messages.MessengerHistory value) return send(player, V5Protocol.MESSENGER_HISTORY, value);
        if (message instanceof Messages.MessengerEvent value) return send(player, V5Protocol.MESSENGER_EVENT, value);
        if (message instanceof Messages.VoiceAvailability value) return send(player, V5Protocol.VOICE_AVAILABILITY, value);
        if (message instanceof Messages.VoiceData value) return send(player, V5Protocol.VOICE_DATA, value);
        if (message instanceof CallMessages.CallSnapshot value) return send(player, V5Protocol.CALL_SNAPSHOT, value);
        throw new IllegalArgumentException("Invalid server message " + message.getClass().getName());
    }

    public boolean sendTabMessage(Player player, String tabId, Component message) {
        if (!hasClient(player)) return false;
        return send(player, V5Protocol.TAB_MESSAGE,
                new Messages.TabMessage<>(tabId, GsonComponentSerializer.gson().serialize(message)));
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] frame) {
        if (!CHANNEL.equals(channel) || !listens(player)) return;
        Session session = sessions.get(player);
        if (!ingress.allow(player.getUniqueId(), frame.length)) {
            if (session != null) session.receiver.close();
            return;
        }
        quota.configure(security.get().transport().assemblyQuotaBytes());
        V5Frames.Reader receiver = session == null ? handshakes : session.receiver;
        V5Protocol.Message<?> message;
        try {
            message = receiver.accept(frame, session != null, System.nanoTime());
        } catch (WireDecodeException exception) {
            ingress.malformed(player.getUniqueId());
            return;
        }
        if (message == null) return;
        if (session == null) {
            if (message.value() instanceof Messages.Hello hello && allowHandshake.test(player)) {
                V5Protocol.negotiate(hello).ifPresent(welcome -> {
                    int capabilities = welcome.capabilities();
                    if (!callSupport.getAsBoolean()) capabilities &= ~V5Protocol.CAP_CALLS;
                    var negotiated = new Messages.Welcome(welcome.protocol(), capabilities);
                    var ready = new Session(capabilities, new V5Frames.Reader(CLIENT_TO_SERVER, quota,
                            bytes -> allowUploadBytes.test(player, bytes),
                            () -> security.get().transport().assemblyTimeoutSeconds() * 1_000_000_000L));
                    if (sendFrame(player, ready, V5Protocol.WELCOME, negotiated)) {
                        sessions.put(player, ready);
                        onReady.accept(player);
                    }
                });
            }
            return;
        }
        if (message.type() == V5Protocol.CALL_ACTION && (session.capabilities & V5Protocol.CAP_CALLS) == 0) return;
        onMessage.accept(player, message);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        remove(event.getPlayer());
    }

    @EventHandler
    public void onUnregister(PlayerUnregisterChannelEvent event) {
        if (CHANNEL.equals(event.getChannel())) remove(event.getPlayer());
    }

    @Override
    public void close() {
        expiry.cancel();
        HandlerList.unregisterAll(this);
        var messenger = plugin.getServer().getMessenger();
        messenger.unregisterIncomingPluginChannel(plugin, CHANNEL, this);
        messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL);
        messenger.unregisterOutgoingPluginChannel(plugin, dmmessenger.protocol.HudPolicy.CHANNEL);
        sessions.values().forEach(session -> session.receiver.close());
        sessions.clear();
    }

    private <T> boolean sendFrame(Player player, Session session, V5Protocol.Type<T> type, T value) {
        try {
            session.sender.send(type, value, frame -> player.sendPluginMessage(plugin, CHANNEL, frame));
            return true;
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("DM Messenger: could not send message type " + type.id() + ": "
                    + exception.getMessage());
            return false;
        }
    }

    private void remove(Player player) {
        Session session = sessions.remove(player);
        if (session != null) session.receiver.close();
    }

    private boolean listens(Player player) {
        return plugin.getServer().getPlayer(player.getUniqueId()) == player
                && player.isConnected() && player.getListeningPluginChannels().contains(CHANNEL);
    }

    private static final class Session {
        private final int capabilities;
        private final V5Frames.Reader receiver;
        private final V5Frames.Sender sender = new V5Frames.Sender(SERVER_TO_CLIENT);

        private Session(int capabilities, V5Frames.Reader receiver) {
            this.capabilities = capabilities;
            this.receiver = receiver;
        }
    }
}
