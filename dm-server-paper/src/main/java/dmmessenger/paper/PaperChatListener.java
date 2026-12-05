package dmmessenger.paper;

import dmmessenger.config.SecurityOptions.NativeChat;
import dmmessenger.security.InputRules;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.ChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Transfers Paper chat to the server-thread router after Paper accepts the event. */
final class PaperChatListener implements Listener {
    private static final int MAX_VIEWERS = 4096;

    @FunctionalInterface
    interface Delivery {
        void send(UUID sender, String text, Predicate<UUID> viewers);
    }

    private record Pending(Player sender, String text, List<Player> viewers) { }

    private final Predicate<Player> current;
    private final Delivery delivery;
    private final Consumer<String> warning;
    private final Supplier<NativeChat> limits;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final IdentityHashMap<Player, Integer> pendingBySender = new IdentityHashMap<>();
    private boolean closed;
    private String warnedConflict;

    PaperChatListener(Predicate<Player> current, Delivery delivery, Consumer<String> warning) {
        this(current, delivery, warning, () -> NativeChat.DEFAULTS);
    }

    PaperChatListener(Predicate<Player> current, Delivery delivery, Consumer<String> warning,
                      Supplier<NativeChat> limits) {
        this.current = current;
        this.delivery = delivery;
        this.warning = warning;
        this.limits = limits;
    }

    void finishStartupRegistration() {
        var handlers = AsyncChatEvent.getHandlerList();
        synchronized (handlers) {
            for (var registration : handlers.getRegisteredListeners()) {
                if (registration.getListener() != this) continue;
                handlers.unregister(registration);
                handlers.register(registration);
                break;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void chat(AsyncChatEvent event) {
        if (event.isCancelled()) return;
        Set<Audience> nativeViewers = event.viewers();
        Player sender = event.getPlayer();
        if (editingConflict() != null || !hasQueueSpace(sender) || nativeViewers.size() > MAX_VIEWERS) {
            nativeViewers.clear();
            event.setCancelled(true);
            return;
        }

        List<Player> viewers = new ArrayList<>();
        for (Audience viewer : nativeViewers) {
            if (viewer instanceof Player player) viewers.add(player);
        }
        // Paper invokes this private audience only after all native chat handlers and cancellation checks.
        // Rendering records the final body and yields an empty native component; DM owns visible delivery.
        var callback = new NativeDelivery(event, sender, List.copyOf(viewers));
        nativeViewers.clear();
        nativeViewers.add(callback);
        event.renderer(callback);
    }

    @SuppressWarnings("deprecation")
    private String editingConflict() {
        boolean afterUs = false;
        for (var registration : AsyncChatEvent.getHandlerList().getRegisteredListeners()) {
            if (registration.getPriority() != EventPriority.HIGHEST) continue;
            if (afterUs && registration.getPlugin().isEnabled()) {
                return registration.getPlugin().getName() + " (later HIGHEST AsyncChatEvent handler)";
            }
            afterUs = registration.getListener() == this;
        }
        // A synchronous editor receives the same viewer set after takeover and cannot restrict individual Players.
        for (var registration : ChatEvent.getHandlerList().getRegisteredListeners()) {
            if (registration.getPriority() != EventPriority.MONITOR && registration.getPlugin().isEnabled()) {
                return registration.getPlugin().getName() + " (synchronous ChatEvent editor)";
            }
        }
        return null;
    }

    void drain() {
        String conflict = editingConflict();
        if (conflict != null && !conflict.equals(warnedConflict)) {
            warning.accept("Native chat is blocked because of " + conflict
                    + ". Configure one chat plugin to own delivery.");
        }
        warnedConflict = conflict;

        int messagesPerTick = limits.get().messagesPerTick();
        for (int i = 0; i < messagesPerTick; i++) {
            Pending message = poll();
            if (message == null) return;
            if (conflict != null || !current.test(message.sender())) continue;
            Set<UUID> viewers = new HashSet<>();
            for (Player viewer : message.viewers()) {
                if (current.test(viewer)) viewers.add(viewer.getUniqueId());
            }
            delivery.send(message.sender().getUniqueId(), message.text(), viewers::contains);
        }
    }

    private synchronized boolean hasQueueSpace(Player sender) {
        NativeChat settings = limits.get();
        return !closed && pending.size() < settings.queueCapacity()
                && pendingBySender.getOrDefault(sender, 0) < settings.perPlayerPending();
    }

    private synchronized void offer(Pending message) {
        if (!hasQueueSpace(message.sender())) return;
        pendingBySender.merge(message.sender(), 1, Integer::sum);
        pending.addLast(message);
    }

    private synchronized Pending poll() {
        Pending message = pending.pollFirst();
        if (message != null) {
            pendingBySender.computeIfPresent(message.sender(), (sender, count) -> count == 1 ? null : count - 1);
        }
        return message;
    }

    synchronized void close() {
        closed = true;
        pending.clear();
        pendingBySender.clear();
    }

    private final class NativeDelivery implements Audience, ChatRenderer {
        private final AsyncChatEvent event;
        private final Player sender;
        private final List<Player> viewers;
        private Component body;
        private boolean delivered;

        private NativeDelivery(AsyncChatEvent event, Player sender, List<Player> viewers) {
            this.event = event;
            this.sender = sender;
            this.viewers = viewers;
        }

        @Override public Component render(Player source, Component displayName, Component message, Audience viewer) {
            if (viewer == this) body = message;
            return Component.empty();
        }

        @Override public void sendMessage(SignedMessage signedMessage, ChatType.Bound chatType) {
            Component message = body;
            body = null;
            Set<Audience> nativeViewers = event.viewers();
            if (delivered || message == null || event.isCancelled()
                    || nativeViewers.size() != 1 || !nativeViewers.contains(this)) return;
            delivered = true;
            String text = PlainTextComponentSerializer.plainText().serialize(message);
            if (InputRules.text(text, InputRules.MAX_TEXT, false)) offer(new Pending(sender, text, viewers));
        }
    }
}
