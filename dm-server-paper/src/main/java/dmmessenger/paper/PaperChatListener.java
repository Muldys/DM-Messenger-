package dmmessenger.paper;

import dmmessenger.config.SecurityOptions.NativeChat;
import dmmessenger.security.InputRules;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AbstractChatEvent;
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
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

/** Transfers Paper chat to the server-thread router after Paper accepts the event. */
final class PaperChatListener implements Listener {
    private static final int MAX_VIEWERS = 4096;

    @FunctionalInterface
    interface Delivery {
        void send(UUID sender, String text, Predicate<UUID> viewers);
    }

    @FunctionalInterface
    interface TabDelivery {
        void send(UUID sender, String tab, String text, Predicate<UUID> viewers);
    }

    private record Viewer(Player player, long session) { }
    private record LegacyStart(Player player, long session, Submission submission, long registration) { }
    private record Start(long session, Submission submission, long registration) { }
    private record Pending(Player sender, long session, String tab, String text, List<Viewer> viewers, long registration) { }
    private record EventKey(SignedMessage message) {
        @Override public boolean equals(Object other) { return other instanceof EventKey key && key.message == message; }
        @Override public int hashCode() { return System.identityHashCode(message); }
    }

    private static final class Submission {
        final Player sender;
        final String tab;
        final String text;
        final long session;
        boolean claimed;
        boolean legacyClaimed;
        Submission(Player sender, String tab, String text, long session) {
            this.sender = sender;
            this.tab = tab;
            this.text = text;
            this.session = session;
        }
    }

    private final Predicate<Player> connected;
    private final Predicate<Player> current;
    private final ToLongFunction<Player> session;
    private final boolean requireCapture;
    private final TabDelivery delivery;
    private final ThreadLocal<Submission> submission = new ThreadLocal<>();
    private final ThreadLocal<LegacyStart> legacyStart = new ThreadLocal<>();
    private final Consumer<String> warning;
    private final Supplier<NativeChat> limits;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final IdentityHashMap<Player, Integer> pendingBySender = new IdentityHashMap<>();
    private final java.util.LinkedHashMap<EventKey, Start> starts = new java.util.LinkedHashMap<>();
    private boolean closed;
    private String warnedConflict;
    // Odd while handler lists are being reordered; events spanning a repair fail closed.
    private volatile long registrationEpoch;

    PaperChatListener(Predicate<Player> current, Delivery delivery, Consumer<String> warning) {
        this(current, delivery, warning, () -> NativeChat.DEFAULTS);
    }

    PaperChatListener(Predicate<Player> current, Delivery delivery, Consumer<String> warning,
                      Supplier<NativeChat> limits) {
        this(current, current, (sender, tab, text, viewers) -> delivery.send(sender, text, viewers), warning, limits);
    }

    PaperChatListener(Predicate<Player> connected, Predicate<Player> current, TabDelivery delivery,
                      Consumer<String> warning, Supplier<NativeChat> limits) {
        this(connected, current, player -> current.test(player) ? 1L : 0L, delivery, warning, limits, false);
    }

    PaperChatListener(Predicate<Player> connected, Predicate<Player> current, ToLongFunction<Player> session,
                      TabDelivery delivery, Consumer<String> warning, Supplier<NativeChat> limits) {
        this(connected, current, session, delivery, warning, limits, true);
    }

    private PaperChatListener(Predicate<Player> connected, Predicate<Player> current, ToLongFunction<Player> session,
                      TabDelivery delivery, Consumer<String> warning, Supplier<NativeChat> limits, boolean requireCapture) {
        this.connected = connected;
        this.current = current;
        this.session = session;
        this.requireCapture = requireCapture;
        this.delivery = delivery;
        this.warning = warning;
        this.limits = limits;
    }

    /** Use Paper's actual legacy + modern event chain, never synthetic auth probes or commands. */
    void submit(Player sender, String tab, String text) {
        if (!connected.test(sender) || !hasQueueSpace(sender)
                || !validTab(tab) || !InputRules.text(text, InputRules.MAX_TEXT, false)
                || text.stripLeading().startsWith("/") || text.indexOf('\u00a7') >= 0) return;
        Submission previous = submission.get();
        submission.set(new Submission(sender, tab, text, session.applyAsLong(sender)));
        try {
            sender.chat(text);
        } finally {
            if (previous == null) submission.remove();
            else submission.set(previous);
        }
    }

    private static boolean validTab(String tab) {
        if (!InputRules.text(tab, InputRules.MAX_TARGET, false)) return false;
        if (tab.equals("general:local") || tab.equals("general:global")) return true;
        if (!tab.startsWith("group:")) return tab.matches("[A-Za-z0-9_-]+");
        try { return Long.parseLong(tab.substring(6)) > 0; }
        catch (NumberFormatException ignored) { return false; }
    }

    private synchronized Submission selectedTab(AbstractChatEvent event) {
        Start start = started(event);
        Submission active = submission.get();
        // The synchronous stage may run after Player.chat returns, on another thread.
        // Its captured event identity must retain the private channel and admission.
        Submission selected = start == null ? active : start.submission();
        if (selected == null) {
            if (active == null || active.sender != event.getPlayer()) return null;
            return new Submission(active.sender, active.tab, active.text, 0L);
        }
        // A nested/replaced event must never lose a private tab and fall back to public chat.
        if (selected.sender != event.getPlayer() || selected.claimed || (active != null && active != selected)
                || (start == null && !selected.text.equals(PlainTextComponentSerializer.plainText().serialize(event.originalMessage()))))
            return new Submission(selected.sender, selected.tab, selected.text, 0L);
        selected.claimed = true;
        return selected;
    }

    void finishStartupRegistration() {
        refreshRegistration();
    }

    private synchronized void refreshRegistration() {
        if (closed || !(captureNeedsMove(AsyncPlayerChatEvent.getHandlerList())
                || captureNeedsMove(AsyncChatEvent.getHandlerList())
                || deliveryNeedsMove(AsyncChatEvent.getHandlerList())
                || deliveryNeedsMove(ChatEvent.getHandlerList()))) return;
        registrationEpoch++;
        try {
            moveCaptureFirst(AsyncPlayerChatEvent.getHandlerList());
            moveCaptureFirst(AsyncChatEvent.getHandlerList());
            moveLast(AsyncChatEvent.getHandlerList());
            moveLast(ChatEvent.getHandlerList());
        } finally { registrationEpoch++; }
    }

    private boolean captureNeedsMove(HandlerList handlers) {
        boolean earlier = false;
        for (var registration : handlers.getRegisteredListeners()) {
            if (registration.getPriority() != EventPriority.LOWEST) continue;
            if (registration.getListener() == this) return earlier;
            earlier = true;
        }
        return false;
    }

    private boolean deliveryNeedsMove(HandlerList handlers) {
        boolean afterUs = false;
        for (var registration : handlers.getRegisteredListeners()) {
            if (registration.getPriority() != EventPriority.HIGHEST) continue;
            if (registration.getListener() == this) afterUs = true;
            else if (afterUs) return true;
        }
        return false;
    }

    private void moveCaptureFirst(HandlerList handlers) {
        synchronized (handlers) {
            var lowest = java.util.Arrays.stream(handlers.getRegisteredListeners())
                    .filter(registration -> registration.getPriority() == EventPriority.LOWEST).toList();
            var capture = lowest.stream().filter(registration -> registration.getListener() == this).findFirst().orElse(null);
            if (capture == null || lowest.getFirst() == capture) return;
            lowest.forEach(handlers::unregister);
            handlers.register(capture);
            lowest.stream().filter(registration -> registration != capture).forEach(handlers::register);
        }
    }

    private void moveLast(HandlerList handlers) {
        synchronized (handlers) {
            org.bukkit.plugin.RegisteredListener own = null, last = null;
            for (var registration : handlers.getRegisteredListeners()) {
                if (registration.getPriority() != EventPriority.HIGHEST) continue;
                last = registration;
                if (registration.getListener() == this) own = registration;
            }
            if (own != null && own != last) {
                handlers.unregister(own);
                handlers.register(own);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void capture(AsyncChatEvent event) {
        LegacyStart start = legacyStart.get();
        legacyStart.remove();
        long value = start != null && start.player() == event.getPlayer() ? start.session()
                : requireCapture ? 0L : session.applyAsLong(event.getPlayer());
        remember(event, new Start(value, start == null ? null : start.submission(),
                start == null ? registrationEpoch : start.registration()));
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST)
    public void capture(AsyncPlayerChatEvent event) {
        Submission selected = submission.get();
        if (selected != null && selected.sender == event.getPlayer() && !selected.legacyClaimed
                && selected.text.equals(event.getMessage())) selected.legacyClaimed = true;
        else selected = null;
        legacyStart.set(new LegacyStart(event.getPlayer(), session.applyAsLong(event.getPlayer()), selected, registrationEpoch));
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.MONITOR)
    public void cancelled(AsyncPlayerChatEvent event) {
        if (!event.isCancelled()) return;
        LegacyStart start = legacyStart.get();
        if (start != null && start.player() == event.getPlayer()) legacyStart.remove();
    }

    private synchronized void remember(AbstractChatEvent event, Start value) {
        starts.putIfAbsent(new EventKey(event.signedMessage()), value);
        while (starts.size() > MAX_VIEWERS) starts.remove(starts.keySet().iterator().next());
    }

    private synchronized long initialSession(AbstractChatEvent event) {
        Start start = started(event);
        return start == null ? requireCapture ? 0L : session.applyAsLong(event.getPlayer()) : start.session();
    }

    private synchronized Start started(AbstractChatEvent event) { return starts.get(new EventKey(event.signedMessage())); }

    private synchronized void forget(AbstractChatEvent event) { starts.remove(new EventKey(event.signedMessage())); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void cancelled(AsyncChatEvent event) { if (event.isCancelled()) forget(event); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void cancelled(ChatEvent event) { if (event.isCancelled()) forget(event); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void chat(AsyncChatEvent event) {
        // Synchronous auth/moderation must see the real body and Player viewers before takeover.
        if (hasSynchronousEditors()) return;
        takeOver(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void chat(ChatEvent event) {
        if (event.isCancelled()) return;
        boolean alreadyTaken = event.viewers().stream().anyMatch(viewer -> viewer instanceof NativeDelivery);
        if (alreadyTaken) {
            // A plugin registered between stages; do not let an opaque earlier audience bypass its policy.
            if (hasSynchronousEditors()) {
                event.viewers().clear();
                event.setCancelled(true);
            }
            return;
        }
        takeOver(event);
    }

    private void takeOver(AbstractChatEvent event) {
        if (event.isCancelled()) return;
        Set<Audience> nativeViewers = event.viewers();
        Player sender = event.getPlayer();
        if (editingConflict() != null || !hasQueueSpace(sender) || nativeViewers.size() > MAX_VIEWERS) {
            nativeViewers.clear();
            event.setCancelled(true);
            return;
        }

        List<Viewer> viewers = new ArrayList<>();
        for (Audience viewer : nativeViewers) {
            if (viewer instanceof Player player) viewers.add(new Viewer(player, session.applyAsLong(player)));
        }
        // Paper invokes this private audience only after all native chat handlers and cancellation checks.
        // Rendering records the final body and yields an empty native component; DM owns visible delivery.
        var callback = new NativeDelivery(event, sender, selectedTab(event), List.copyOf(viewers));
        nativeViewers.clear();
        nativeViewers.add(callback);
        event.renderer(callback);
    }

    private boolean hasSynchronousEditors() {
        for (var registration : ChatEvent.getHandlerList().getRegisteredListeners()) {
            if (registration.getListener() != this && registration.getPriority() != EventPriority.MONITOR
                    && registration.getPlugin().isEnabled()) return true;
        }
        return false;
    }

    private String editingConflict() {
        boolean synchronous = hasSynchronousEditors();
        HandlerList handlers = synchronous ? ChatEvent.getHandlerList() : AsyncChatEvent.getHandlerList();
        boolean afterUs = false;
        for (var registration : handlers.getRegisteredListeners()) {
            if (registration.getPriority() != EventPriority.HIGHEST) continue;
            if (afterUs && registration.getPlugin().isEnabled()) {
                return registration.getPlugin().getName() + " (later HIGHEST "
                        + (synchronous ? "ChatEvent" : "AsyncChatEvent") + " handler)";
            }
            afterUs = registration.getListener() == this;
        }
        return null;
    }

    void drain() {
        // Plugins may install authentication handlers after asynchronous initialization.
        // Repair on the server thread before accepting the next event chain.
        refreshRegistration();
        String conflict = editingConflict();
        if (conflict != null && !conflict.equals(warnedConflict)) {
            warning.accept("Native chat is blocked because of " + conflict
                    + ". Waiting for handler registration to stabilize.");
        }
        warnedConflict = conflict;

        int messagesPerTick = limits.get().messagesPerTick();
        for (int i = 0; i < messagesPerTick; i++) {
            Pending message = poll();
            if (message == null) return;
            if (conflict != null || message.registration() != registrationEpoch
                    || (registrationEpoch & 1L) != 0 || !current.test(message.sender())
                    || session.applyAsLong(message.sender()) != message.session()) continue;
            var viewers = new java.util.HashMap<UUID, Viewer>();
            for (Viewer viewer : message.viewers()) {
                if (viewer.session() > 0 && current.test(viewer.player())
                        && session.applyAsLong(viewer.player()) == viewer.session()) viewers.put(viewer.player().getUniqueId(), viewer);
            }
            delivery.send(message.sender().getUniqueId(), message.tab(), message.text(), id -> {
                Viewer viewer = viewers.get(id);
                return viewer != null && current.test(viewer.player())
                        && session.applyAsLong(viewer.player()) == viewer.session();
            });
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
        starts.clear();
    }

    private final class NativeDelivery implements Audience, ChatRenderer {
        private final AbstractChatEvent event;
        private final Player sender;
        private final String tab;
        private final long initialSession;
        private final long initialRegistration;
        private final List<Viewer> viewers;
        private Component body;
        private boolean delivered;

        private NativeDelivery(AbstractChatEvent event, Player sender, Submission selected, List<Viewer> viewers) {
            this.event = event;
            this.sender = sender;
            this.tab = selected == null ? null : selected.tab;
            this.initialSession = selected == null ? initialSession(event) : selected.session;
            Start start = started(event);
            this.initialRegistration = start == null ? registrationEpoch : start.registration();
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
            forget(event);
            if (delivered || message == null || initialSession <= 0 || event.isCancelled()
                    || initialRegistration != registrationEpoch || (initialRegistration & 1L) != 0
                    || nativeViewers.size() != 1 || !nativeViewers.contains(this)) return;
            delivered = true;
            String text = PlainTextComponentSerializer.plainText().serialize(message);
            if (InputRules.text(text, InputRules.MAX_TEXT, false))
                offer(new Pending(sender, initialSession, tab, text, viewers, initialRegistration));
        }
    }
}
