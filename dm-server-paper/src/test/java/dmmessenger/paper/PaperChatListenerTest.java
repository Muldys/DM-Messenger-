package dmmessenger.paper;

import dmmessenger.config.SecurityOptions.NativeChat;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AbstractChatEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.ChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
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

    @Test void laterHighestEditorIsRecoveredByNormalTickWithoutAnotherStartupEvent() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        var handlers = AsyncChatEvent.getHandlerList();
        var own = registration(fixture.listener, "DMMessenger");
        var editor = registration(new Listener() { }, "Moderation");
        handlers.register(own);
        try {
            fixture.listener.finishStartupRegistration();
            // Simulate an authentication plugin registering after its database initialization.
            handlers.register(editor);
            var conflicted = event(sender, sender);
            fixture.listener.chat(conflicted);
            assertTrue(conflicted.isCancelled());
            assertTrue(conflicted.viewers().isEmpty());
            fixture.drain();
            fixture.drain();
            assertTrue(fixture.warnings.isEmpty());
            var registered = handlers.getRegisteredListeners();
            assertSame(own, registered[registered.length - 1]);
            fixture.drain();
            assertSame(registered, handlers.getRegisteredListeners(), "stable ticks must not rebuild handler lists");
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

    @Test void queuedMessageFromBeforeLateRegistrationDoesNotBypassTheNewHandler() {
        var fixture = new Fixture();
        Player sender = fixture.connect();
        var handlers = AsyncChatEvent.getHandlerList();
        var own = registration(fixture.listener, "DMMessenger");
        var auth = registration(new Listener() { }, "RokiAuth");
        handlers.register(own);
        try {
            var pending = event(sender, sender);
            fixture.listener.chat(pending);
            finish(pending);
            handlers.register(auth);
            fixture.drain();
            assertTrue(fixture.deliveries.isEmpty(), "old work did not pass the new handler chain");
            var accepted = event(sender, sender);
            fixture.listener.chat(accepted);
            finish(accepted);
            fixture.drain();
            assertEquals(1, fixture.deliveries.size());
        } finally {
            handlers.unregister(own);
            handlers.unregister(auth);
        }
    }

    @Test void inFlightGroupMessageCrossingRegistrationRepairIsDroppedWithoutPublicFallback() {
        var f = new SubmissionFixture();
        f.legacy = true;
        Player sender = f.connect();
        var handlers = AsyncChatEvent.getHandlerList();
        var own = registration(f.listener, "DMMessenger");
        var auth = registration(new Listener() { }, "RokiAuth");
        handlers.register(own);
        try {
            f.before = event -> {
                handlers.register(auth);
                f.listener.drain();
            };
            f.listener.submit(sender, "group:7", "private body during registration");
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty());
            f.before = event -> { };
            f.listener.submit(sender, "group:7", "next private body");
            f.listener.drain();
            assertEquals(1, f.deliveries.size());
            assertEquals("group:7", f.deliveries.getFirst().tab());
        } finally {
            handlers.unregister(own);
            handlers.unregister(auth);
        }
    }

    @Test void lateSynchronousHighestAuthStillCancelsPasswordsAndRestrictsRecipients() {
        var f = new SubmissionFixture();
        f.legacy = true;
        f.synchronous = true;
        Player sender = f.connect();
        Player denied = f.connect();
        var handlers = ChatEvent.getHandlerList();
        var own = registration(f.listener, "DMMessenger");
        var auth = registration(new Listener() { }, "RokiAuth");
        handlers.register(own);
        try {
            f.listener.finishStartupRegistration();
            handlers.register(auth);
            f.listener.drain();
            f.beforeSync = event -> event.setCancelled(true);
            f.listener.submit(sender, "general", "test password");
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty());
            f.beforeSync = event -> {
                event.message(Component.text("edited by auth"));
                event.viewers().remove(denied);
            };
            f.listener.submit(sender, "group:7", "accepted group body");
            f.listener.drain();
            assertEquals(1, f.deliveries.size());
            assertEquals("edited by auth", f.deliveries.getFirst().text());
            assertEquals("group:7", f.deliveries.getFirst().tab());
            assertFalse(f.deliveries.getFirst().viewers().contains(f.ids.get(denied)));
        } finally {
            handlers.unregister(own);
            handlers.unregister(auth);
        }
    }

    @Test void lateAsyncAuthPasswordGrantCannotPublishPasswordAfterRecovery() {
        var f = new SubmissionFixture();
        f.legacy = true;
        Player sender = f.connect();
        f.authorized.remove(sender);
        var handlers = AsyncChatEvent.getHandlerList();
        var own = registration(f.listener, "DMMessenger");
        var auth = registration(new Listener() { }, "RokiAuth");
        handlers.register(own);
        try {
            f.listener.finishStartupRegistration();
            handlers.register(auth);
            f.listener.drain();
            f.before = event -> f.authorized.add(sender);
            f.listener.submit(sender, "general", "test password");
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty(), "initial admission must survive grant-without-cancel");
            f.before = event -> event.message(Component.text("accepted after login"));
            f.listener.submit(sender, "general", "hello");
            f.listener.drain();
            assertEquals(1, f.deliveries.size());
            assertEquals("accepted after login", f.deliveries.getFirst().text());
        } finally {
            handlers.unregister(own);
            handlers.unregister(auth);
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

    @Test void modTextUsesNativeChatThenFinalBodyTabAndViewerPolicyExactlyOnce() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        Player allowed = f.connect();
        Player rejected = f.connect();
        f.before = event -> {
            event.message(Component.text("filtered"));
            event.viewers().remove(rejected);
        };
        f.listener.submit(sender, "group:7", "raw body");
        assertEquals(List.of("raw body"), f.raw);
        assertTrue(f.deliveries.isEmpty());
        f.listener.drain();
        assertEquals(List.of(new TabDelivered("group:7", "filtered", List.of(f.ids.get(sender), f.ids.get(allowed)))), f.deliveries);
    }

    @Test void legacyRewriteKeepsTheSelectedPrivateChannel() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.legacy = true;
        f.beforeLegacy = event -> event.setMessage("legacy filtered body");
        f.listener.submit(sender, "group:7", "raw group body");
        f.listener.drain();
        assertEquals("group:7", f.deliveries.getFirst().tab());
        assertEquals("legacy filtered body", f.deliveries.getFirst().text());
    }

    @Test void cancelledAuthPasswordNeverReachesDmDelivery() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.before = event -> event.setCancelled(true);
        f.listener.submit(sender, "general", "private credential");
        assertEquals(List.of("private credential"), f.raw, "the real auth listener still receives the submitted body");
        f.listener.drain();
        assertTrue(f.deliveries.isEmpty());
    }

    @Test void authorizationGrantedWhileHandlingPasswordCannotPublishThatPassword() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.authorized.remove(sender);
        f.before = event -> f.authorized.add(sender);
        f.listener.submit(sender, "general", "private credential");
        f.listener.drain();
        assertEquals(List.of("private credential"), f.raw);
        assertTrue(f.deliveries.isEmpty(), "authorization at submission must be preserved even if auth forgot to cancel");
        f.before = event -> { };
        f.listener.submit(sender, "general:global", "hello after login");
        f.listener.drain();
        assertEquals("general:global", f.deliveries.getFirst().tab());
    }

    @Test void vanillaPasswordRetainsDeniedStateAcrossAsyncAndSynchronousAuth() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.authorized.remove(sender);
        var vanilla = event(sender, sender);
        f.listener.capture(legacy(sender));
        f.listener.capture(vanilla);
        f.authorized.add(sender);
        f.listener.chat(vanilla);
        finish(vanilla);
        f.listener.drain();
        assertTrue(f.deliveries.isEmpty());

        var auth = registration(new Listener() { }, "CustomAuth", EventPriority.NORMAL);
        ChatEvent.getHandlerList().register(auth);
        try {
            f.authorized.remove(sender);
            var async = event(sender, sender);
            f.listener.capture(legacy(sender));
            f.listener.capture(async);
            f.listener.chat(async);
            f.authorized.add(sender);
            var sync = synchronous(async);
            f.listener.chat(sync);
            finish(sync);
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty());
        } finally { ChatEvent.getHandlerList().unregister(auth); }
    }

    @Test void legacyAuthCannotPublishThePasswordWhenItGrantsBeforeModernEvents() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.authorized.remove(sender);
        f.listener.capture(legacy(sender));
        f.authorized.add(sender);
        var password = event(sender, sender);
        f.listener.capture(password);
        f.listener.chat(password);
        finish(password);
        f.listener.drain();
        assertTrue(f.deliveries.isEmpty());

        f.listener.capture(legacy(sender));
        var normal = event(sender, sender);
        f.listener.capture(normal);
        f.listener.chat(normal);
        finish(normal);
        f.listener.drain();
        assertEquals(1, f.deliveries.size(), "fresh authenticated vanilla input stays available");
    }

    @Test void startupPlacesAdmissionCaptureBeforeAlreadyRegisteredLowestAuthHandlers() {
        var f = new SubmissionFixture();
        for (var handlers : List.of(AsyncPlayerChatEvent.getHandlerList(), AsyncChatEvent.getHandlerList())) {
            var auth = registration(new Listener() { }, "CustomAuth", EventPriority.LOWEST);
            var capture = registration(f.listener, "DMMessenger", EventPriority.LOWEST);
            var delivery = registration(f.listener, "DMMessenger", EventPriority.HIGHEST);
            handlers.register(auth);
            handlers.register(capture);
            handlers.register(delivery);
            try {
                f.listener.finishStartupRegistration();
                var lowest = java.util.Arrays.stream(handlers.getRegisteredListeners())
                        .filter(registration -> registration.getPriority() == EventPriority.LOWEST).toList();
                assertSame(capture, lowest.getFirst());
            } finally {
                handlers.unregister(auth);
                handlers.unregister(capture);
                handlers.unregister(delivery);
            }
        }
    }

    @Test void queuedTextAndViewersNeverSurviveRevocationAndRegrant() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        Player receiver = f.connect();
        f.listener.submit(sender, "general", "old admission");
        f.epochs.put(sender, 2L);
        f.listener.drain();
        assertTrue(f.deliveries.isEmpty(), "a newly allowed session cannot inherit queued text");

        f.listener.submit(sender, "general", "new admission");
        f.epochs.put(receiver, 2L);
        f.listener.drain();
        assertEquals(List.of(f.ids.get(sender)), f.deliveries.getFirst().viewers());
    }

    @Test void commandsInvalidTargetsOversizeAndDisconnectedSendersNeverReachNativeDispatch() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        for (String command : List.of("/op anyone", "  /login password")) f.listener.submit(sender, "general", command);
        for (String tab : List.of("", "group:invalid", "group:-1", "group:0", "/say", "general:unknown"))
            f.listener.submit(sender, tab, "text");
        f.listener.submit(sender, "general", "x".repeat(2001));
        f.listener.submit(sender, "general", "illegal\u00a7code");
        f.ids.remove(sender);
        f.listener.submit(sender, "general", "disconnected");
        assertTrue(f.raw.isEmpty());
        f.listener.drain();
        assertTrue(f.deliveries.isEmpty());
    }

    @Test void nativeSubmissionScopeDoesNotBleedIntoFollowingVanillaMessages() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.listener.submit(sender, "admin", "mod message");
        var vanilla = event(sender, sender);
        f.listener.capture(legacy(sender));
        f.listener.capture(vanilla);
        f.listener.chat(vanilla);
        finish(vanilla);
        f.listener.drain();
        assertEquals("admin", f.deliveries.getFirst().tab());
        assertNull(f.deliveries.get(1).tab());
    }

    @Test void unexpectedOriginalMessageCannotTurnPrivateSubmissionIntoPublicChat() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.original = text -> "replaced original";
        f.listener.submit(sender, "group:7", "private group body");
        f.listener.drain();
        assertTrue(f.deliveries.isEmpty());
        f.original = java.util.function.UnaryOperator.identity();
        f.listener.submit(sender, "group:7", "next private group body");
        f.listener.drain();
        assertEquals("group:7", f.deliveries.getFirst().tab());
    }

    @Test void synchronousAuthSeesUnchangedPlayerViewersAndCanCancelOrRewriteBeforeTakeover() {
        var f = new Fixture();
        Player sender = f.connect();
        Player allowed = f.connect();
        Player denied = f.connect();
        var auth = registration(new Listener() { }, "CustomAuth", EventPriority.LOW);
        var own = registration(f.listener, "DMMessenger");
        var handlers = ChatEvent.getHandlerList();
        handlers.register(auth);
        handlers.register(own);
        try {
            var early = event(sender, sender, allowed, denied);
            f.listener.chat(early);
            assertFalse(early.isCancelled());
            assertEquals(Set.of(sender, allowed, denied), early.viewers(), "auth must receive actual Player recipients");
            var cancelled = synchronous(early);
            cancelled.setCancelled(true);
            f.listener.chat(cancelled);
            finish(cancelled);
            f.drain();
            assertTrue(f.deliveries.isEmpty());

            var accepted = synchronous(early);
            accepted.message(Component.text("sync-filtered body"));
            accepted.viewers().remove(denied);
            f.listener.chat(accepted);
            finish(accepted);
            f.drain();
            assertEquals(1, f.deliveries.size());
            assertEquals("sync-filtered body", f.deliveries.getFirst().text());
            assertEquals(Set.of(f.sessions.get(sender), f.sessions.get(allowed)), Set.copyOf(f.deliveries.getFirst().viewers()));
            assertTrue(f.warnings.isEmpty());
        } finally {
            handlers.unregister(auth);
            handlers.unregister(own);
        }
    }

    @Test void deferredSynchronousEditorKeepsSelectedGroupAcrossThreads() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.connect();
        f.legacy = true;
        f.synchronous = true;
        var callbacks = new ArrayList<Runnable>();
        f.syncDispatch = callbacks::add;
        f.beforeSync = event -> event.message(Component.text("edited group message"));
        var editor = registration(new Listener() { }, "CustomChat", EventPriority.NORMAL);
        ChatEvent.getHandlerList().register(editor);
        try {
            f.listener.submit(sender, "group:7", "group message");
            assertTrue(f.deliveries.isEmpty());
            java.util.concurrent.CompletableFuture.runAsync(callbacks.removeFirst()).join();
            f.listener.drain();
            assertEquals(1, f.deliveries.size());
            assertEquals("group:7", f.deliveries.getFirst().tab(), "a group message must never become public chat");
            assertEquals("edited group message", f.deliveries.getFirst().text());
        } finally { ChatEvent.getHandlerList().unregister(editor); }
    }

    @Test void cancelledOrRevokedDeferredGroupDoesNotFallBackToPublicChat() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        f.legacy = true;
        f.synchronous = true;
        var callbacks = new ArrayList<Runnable>();
        f.syncDispatch = callbacks::add;
        var editor = registration(new Listener() { }, "CustomChat", EventPriority.NORMAL);
        ChatEvent.getHandlerList().register(editor);
        try {
            f.beforeSync = event -> event.setCancelled(true);
            f.listener.submit(sender, "group:7", "cancelled group message");
            java.util.concurrent.CompletableFuture.runAsync(callbacks.removeFirst()).join();
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty());

            f.beforeSync = event -> { };
            f.listener.submit(sender, "group:7", "old group admission");
            f.epochs.put(sender, 2L);
            java.util.concurrent.CompletableFuture.runAsync(callbacks.removeFirst()).join();
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty());
        } finally { ChatEvent.getHandlerList().unregister(editor); }
    }

    @Test void synchronousLateCancellationSuppressesDeliveryAndNoEditorStageDoesNotDuplicate() {
        var f = new Fixture();
        Player sender = f.connect();
        var auth = registration(new Listener() { }, "CustomAuth", EventPriority.NORMAL);
        ChatEvent.getHandlerList().register(auth);
        try {
            var early = event(sender, sender);
            f.listener.chat(early);
            var lateCancelled = synchronous(early);
            f.listener.chat(lateCancelled);
            lateCancelled.setCancelled(true);
            finish(lateCancelled);
            f.drain();
            assertTrue(f.deliveries.isEmpty());
        } finally {
            ChatEvent.getHandlerList().unregister(auth);
        }
        var early = event(sender, sender);
        f.listener.chat(early);
        var synchronous = synchronous(early);
        f.listener.chat(synchronous);
        finish(synchronous);
        f.drain();
        assertEquals(1, f.deliveries.size());
    }

    @Test void synchronousScopedSubmissionPreservesPrivateTabAndInitialAuthorization() {
        var f = new SubmissionFixture();
        Player sender = f.connect();
        Player allowed = f.connect();
        Player filtered = f.connect();
        f.synchronous = true;
        var auth = registration(new Listener() { }, "CustomAuth", EventPriority.LOW);
        ChatEvent.getHandlerList().register(auth);
        try {
            f.beforeSync = event -> {
                assertEquals(Set.copyOf(f.ids.keySet()), event.viewers());
                event.message(Component.text("sync rewritten"));
                event.viewers().remove(filtered);
            };
            f.listener.submit(sender, "group:7", "private group body");
            f.listener.drain();
            assertEquals(List.of(new TabDelivered("group:7", "sync rewritten", List.of(f.ids.get(sender), f.ids.get(allowed)))), f.deliveries);
            f.deliveries.clear();
            f.authorized.remove(sender);
            f.beforeSync = event -> f.authorized.add(sender);
            f.listener.submit(sender, "general", "private credential");
            f.listener.drain();
            assertTrue(f.deliveries.isEmpty(), "granting auth in the sync stage cannot publish the password");
        } finally {
            ChatEvent.getHandlerList().unregister(auth);
        }
    }

    @Test void synchronousSamePriorityEditorIsRecoveredByNormalTick() {
        var f = new Fixture();
        Player sender = f.connect();
        var own = registration(f.listener, "DMMessenger");
        var editor = registration(new Listener() { }, "SyncModerator");
        var handlers = ChatEvent.getHandlerList();
        handlers.register(own);
        handlers.register(editor);
        try {
            var early = event(sender, sender);
            f.listener.chat(early);
            assertEquals(Set.of(sender), early.viewers());
            var conflicted = synchronous(early);
            f.listener.chat(conflicted);
            assertTrue(conflicted.isCancelled());
            f.drain();
            assertTrue(f.warnings.isEmpty());
            var accepted = synchronous(event(sender, sender));
            f.listener.chat(accepted);
            finish(accepted);
            f.drain();
            assertEquals(1, f.deliveries.size());
        } finally {
            handlers.unregister(own);
            handlers.unregister(editor);
        }
    }

    private record TabDelivered(String tab, String text, List<UUID> viewers) { }

    private static final class SubmissionFixture {
        final Map<Player, UUID> ids = new java.util.LinkedHashMap<>();
        final Set<Player> authorized = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<Player, Long> epochs = new IdentityHashMap<>();
        final List<String> raw = new ArrayList<>();
        final List<TabDelivered> deliveries = new ArrayList<>();
        java.util.function.Consumer<AsyncChatEvent> before = event -> { };
        java.util.function.Consumer<AsyncPlayerChatEvent> beforeLegacy = event -> { };
        java.util.function.Consumer<ChatEvent> beforeSync = event -> { };
        java.util.function.Consumer<Runnable> syncDispatch = Runnable::run;
        boolean synchronous;
        boolean legacy;
        java.util.function.UnaryOperator<String> original = java.util.function.UnaryOperator.identity();
        final PaperChatListener listener = new PaperChatListener(ids::containsKey,
                player -> ids.containsKey(player) && authorized.contains(player),
                player -> ids.containsKey(player) && authorized.contains(player) ? epochs.getOrDefault(player, 0L) : 0L,
                (sender, tab, text, viewers) -> deliveries.add(new TabDelivered(tab, text,
                        ids.values().stream().filter(viewers).distinct().toList())), ignored -> { }, () -> NativeChat.DEFAULTS);

        Player connect() {
            UUID id = UUID.randomUUID();
            Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "getUniqueId" -> id;
                        case "chat" -> {
                            String text = (String) args[0];
                            raw.add(text);
                            if (legacy) {
                                var event = new AsyncPlayerChatEvent(false, (Player) proxy, text, new LinkedHashSet<>(ids.keySet()));
                                listener.capture(event);
                                beforeLegacy.accept(event);
                                listener.cancelled(event);
                                if (event.isCancelled()) yield null;
                                text = event.getMessage();
                            }
                            Component body = Component.text(text);
                            var event = new AsyncChatEvent(false, (Player) proxy, new LinkedHashSet<>(ids.keySet()),
                                    ChatRenderer.defaultRenderer(), body, Component.text(original.apply(text)), SignedMessage.system(text, null));
                            if (legacy) listener.capture(event);
                            before.accept(event);
                            listener.chat(event);
                            if (synchronous) {
                                var sync = synchronous(event);
                                syncDispatch.accept(() -> {
                                    beforeSync.accept(sync);
                                    listener.chat(sync);
                                    finish(sync);
                                });
                            } else finish(event);
                            yield null;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            ids.put(player, id);
            epochs.put(player, 1L);
            authorized.add(player);
            return player;
        }
    }

    private static AsyncChatEvent event(Player sender, Audience... viewers) {
        Component original = Component.text("original");
        return new AsyncChatEvent(true, sender, new LinkedHashSet<>(List.of(viewers)), ChatRenderer.defaultRenderer(),
                original, original, SignedMessage.system("original", null));
    }

    @SuppressWarnings("deprecation")
    private static AsyncPlayerChatEvent legacy(Player player) {
        return new AsyncPlayerChatEvent(true, player, "original", new LinkedHashSet<>(List.of(player)));
    }

    private static ChatEvent synchronous(AsyncChatEvent event) {
        var synchronous = new ChatEvent(event.getPlayer(), event.viewers(), event.renderer(), event.message(),
                event.originalMessage(), event.signedMessage());
        synchronous.setCancelled(event.isCancelled());
        return synchronous;
    }

    private static void finish(AbstractChatEvent event) {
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
        return registration(listener, name, EventPriority.HIGHEST);
    }

    private static RegisteredListener registration(Listener listener, String name, EventPriority priority) {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "isEnabled" -> true;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        return new RegisteredListener(listener, (delegate, event) -> { }, priority, plugin, true);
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
