package dmmessenger.paper;

import dmmessenger.config.SecurityOptions.NativeChat;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class PaperChatListenerTest {
    @Test void paperCallbackQueuesFinalBodyOnceAndKeepsOnlySelectedPlayerSessions() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        Player allowed = fixture.connect();
        Player stale = fixture.connect();
        UUID staleId = fixture.sessions.get(stale);
        var event = event(sender, allowed, stale, Audience.empty());

        fixture.listener.chat(event);
        assertFalse(event.isCancelled());
        assertEquals(1, event.viewers().size());
        assertFalse(event.viewers().contains(allowed));
        fixture.drain();
        assertTrue(fixture.deliveries.isEmpty());

        event.message(Component.text("filtered ").append(Component.text("message")));
        finish(event);
        finish(event);
        fixture.sessions.remove(stale);
        fixture.connect(staleId);
        assertTrue(fixture.deliveries.isEmpty());
        fixture.drain();

        assertEquals(List.of(new Delivered(fixture.sessions.get(sender), "filtered message",
                List.of(fixture.sessions.get(allowed)))), fixture.deliveries);
    }

    @Test void priorAndLateNativeCancellationsSuppressDelivery() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        var alreadyCancelled = event(sender, sender);
        alreadyCancelled.setCancelled(true);
        fixture.listener.chat(alreadyCancelled);
        assertEquals(Set.of(sender), alreadyCancelled.viewers());
        assertTrue(alreadyCancelled.isCancelled());

        var lateCancelled = event(sender, sender);
        fixture.listener.chat(lateCancelled);
        lateCancelled.setCancelled(true);
        finish(lateCancelled);
        fixture.drain();
        assertTrue(fixture.deliveries.isEmpty());
    }

    @Test void audienceVetoAndAdditionalNativeViewerPreventOwnDelivery() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        var cleared = event(sender, sender);
        fixture.listener.chat(cleared);
        cleared.viewers().clear();
        finish(cleared);

        var additional = event(sender, sender);
        fixture.listener.chat(additional);
        additional.viewers().add(sender);
        finish(additional);
        fixture.drain();
        assertTrue(fixture.deliveries.isEmpty());
    }

    @Test void laterHighestEditorBlocksChatUntilStartupRegistrationMovesUsAfterIt() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        var handlers = AsyncChatEvent.getHandlerList();
        var own = registration(fixture.listener, "DMMessenger");
        var editor = registration(new Listener() { }, "Moderation");
        handlers.register(own);
        handlers.register(editor);
        try {
            var conflicted = event(sender, sender);
            fixture.listener.chat(conflicted);
            assertTrue(conflicted.isCancelled());
            assertTrue(conflicted.viewers().isEmpty());
            fixture.drain();
            fixture.drain();
            assertEquals(1, fixture.warnings.size());
            assertTrue(fixture.warnings.getFirst().contains("Moderation"));

            fixture.listener.finishStartupRegistration();
            var event = event(sender, sender);
            fixture.listener.chat(event);
            finish(event);
            fixture.drain();
            assertEquals(1, fixture.deliveries.size());
        } finally {
            handlers.unregister(own);
            handlers.unregister(editor);
        }
    }

    @Test void eachSenderAndTickAreBoundedAndCloseDropsPendingMessages() {
        var fixture = new Fixture();
        NativeChat defaults = NativeChat.DEFAULTS;
        Player sender = fixture.connect();
        for (int i = 0; i <= defaults.perPlayerPending(); i++) {
            var event = event(sender, sender);
            fixture.listener.chat(event);
            finish(event);
        }
        fixture.drain();
        assertEquals(defaults.perPlayerPending(), fixture.deliveries.size());
        fixture.deliveries.clear();

        for (int i = 0; i <= defaults.queueCapacity(); i++) {
            var event = event(fixture.connect());
            fixture.listener.chat(event);
            finish(event);
            assertEquals(i == defaults.queueCapacity(), event.isCancelled());
        }
        fixture.drain();
        assertEquals(defaults.messagesPerTick(), fixture.deliveries.size());
        fixture.listener.close();
        fixture.drain();
        assertEquals(defaults.messagesPerTick(), fixture.deliveries.size());
    }

    @Test void loweringLimitsRetainsAcceptedMessagesAndUsesTheNewDrainBudget() {
        var options = new AtomicReference<>(new NativeChat(18, 3, 5));
        var fixture = new Fixture(options::get);
        Player sender = fixture.connect();
        for (int i = 0; i < 18; i++) {
            var event = event(i < 15 ? fixture.connect() : sender);
            fixture.listener.chat(event);
            assertFalse(event.isCancelled());
            finish(event);
        }

        options.set(new NativeChat(16, 1, 2));
        var overCapacity = event(fixture.connect());
        fixture.listener.chat(overCapacity);
        assertTrue(overCapacity.isCancelled());
        fixture.drain();
        assertEquals(2, fixture.deliveries.size());
        fixture.drain();
        assertEquals(4, fixture.deliveries.size());

        var overSenderLimit = event(sender);
        fixture.listener.chat(overSenderLimit);
        assertTrue(overSenderLimit.isCancelled());
        var newcomer = event(fixture.connect());
        fixture.listener.chat(newcomer);
        assertFalse(newcomer.isCancelled());
        finish(newcomer);

        for (int tick = 0; tick < 8; tick++) fixture.drain();
        assertEquals(19, fixture.deliveries.size());
        UUID senderId = fixture.sessions.get(sender);
        assertEquals(3, fixture.deliveries.stream().filter(message -> message.sender().equals(senderId)).count());
    }

    @Test void disconnectedSenderIsDroppedAndDisablePreventsAnyLaterCallback() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        var event = event(sender, sender);
        fixture.listener.chat(event);
        finish(event);
        fixture.sessions.remove(sender);
        fixture.drain();
        assertTrue(fixture.deliveries.isEmpty());

        Player other = fixture.connect();
        var pendingNative = event(other, other);
        fixture.listener.chat(pendingNative);
        fixture.listener.close();
        finish(pendingNative);
        fixture.drain();
        assertTrue(fixture.deliveries.isEmpty());
    }

    private static AsyncChatEvent event(Player sender, Audience... viewers) {
        Component original = Component.text("original");
        return new AsyncChatEvent(true, sender, new LinkedHashSet<>(List.of(viewers)), ChatRenderer.defaultRenderer(),
                original, original, SignedMessage.system("original", null));
    }

    private static void finish(AsyncChatEvent event) {
        if (event.isCancelled()) return;
        for (Audience viewer : event.viewers()) {
            Component output = event.renderer().render(event.getPlayer(), Component.empty(), event.message(), viewer);
            assertEquals(Component.empty(), output);
            if (!(viewer instanceof Player)) {
                viewer.sendMessage(event.signedMessage(), ChatType.CHAT.bind(Component.empty()));
            }
        }
    }

    private static RegisteredListener registration(Listener listener, String name) {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> true;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new RegisteredListener(listener, (delegate, event) -> { }, EventPriority.HIGHEST, plugin, true);
    }

    private record Delivered(UUID sender, String text, List<UUID> viewers) { }

    private static final class Fixture {
        final Map<Player, UUID> sessions = new IdentityHashMap<>();
        final List<Delivered> deliveries = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final PaperChatListener listener;
        boolean draining;

        Fixture() { this(() -> NativeChat.DEFAULTS); }

        Fixture(Supplier<NativeChat> limits) {
            listener = new PaperChatListener(sessions::containsKey, (sender, text, viewers) ->
                    deliveries.add(new Delivered(sender, text,
                            sessions.values().stream().filter(viewers).distinct().toList())), warnings::add, limits);
        }

        Player connect() { return connect(UUID.randomUUID()); }

        Player connect(UUID uuid) {
            Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "getUniqueId" -> {
                            assertTrue(draining, "player identity must be read only while draining on the main thread");
                            yield uuid;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            sessions.put(player, uuid);
            return player;
        }

        void drain() {
            draining = true;
            try { listener.drain(); }
            finally { draining = false; }
        }
    }
}
