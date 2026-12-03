package dmmessenger.messenger;

import dmmessenger.config.ConfigSnapshot;
import dmmessenger.messenger.MessengerRepository.KnownPlayer;
import dmmessenger.messenger.MessengerRepository.SavedMessage;
import dmmessenger.messenger.PrivateMessagePlatform.Notice;
import dmmessenger.messenger.PrivateMessagePlatform.Session;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.moderation.ModerationRepository.ActiveMute;
import dmmessenger.security.RequestGuard;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class PrivateMessageServiceTest {
    private static final UUID SENDER = UUID.randomUUID();
    private static final UUID RECEIVER = UUID.randomUUID();

    @Test
    void requiresPermissionAndRespectsMuteUnlessBypassed() {
        Fixture f = new Fixture();
        f.denied.add("dmmessenger.private.send");
        assertEquals(0, f.send("hello"));
        assertEquals(List.of(Notice.NO_PERMISSION), f.notices);
        assertEquals(0, f.lookups);

        f.denied.clear();
        f.mute = new ActiveMute(SENDER, "Alex", "Admin", null, 0, null);
        assertEquals(0, f.send("hello"));
        assertEquals(1, f.muteNotices);
        assertEquals(0, f.lookups);

        f.bypasses.add("dmmessenger.mute.bypass");
        assertEquals(1, f.send("hello :smile:"));
        assertEquals("hello ☺", f.deliveries.getFirst().message().body());
    }

    @Test
    void disabledAndIgnoredRecipientsRequireSeparateBypasses() {
        Fixture f = new Fixture();
        f.service.loadSettings(Map.of(RECEIVER, false));
        f.ignored = true;
        assertEquals(0, f.send("hello"));
        assertEquals(List.of(Notice.TARGET_DISABLED), f.notices);

        f.bypasses.add("dmmessenger.private.bypass.toggle");
        assertEquals(1, f.send("hello"));
        assertEquals(Notice.IGNORED, f.notices.getLast());
        assertTrue(f.saved.isEmpty());

        f.bypasses.add("dmmessenger.private.bypass.ignore");
        f.send("hello");
        assertEquals(1, f.deliveries.size());
    }

    @Test
    void persistsKnownOfflineRecipientAndRepliesByUuidAfterNameChange() {
        Fixture f = new Fixture();
        f.players.remove(RECEIVER);
        f.known = new KnownPlayer(RECEIVER, "Steve");
        assertEquals(1, f.service.send(SENDER, "steve", "  hello  "));
        var delivery = f.deliveries.getFirst();
        assertNull(delivery.receiver());
        assertEquals(RECEIVER, delivery.message().receiverUuid());
        assertEquals("Steve", delivery.message().receiverName());
        assertEquals("hello", delivery.message().body());
        assertNull(delivery.message().readAt());

        f.players.put(RECEIVER, new Session(RECEIVER, "NewName", 3));
        assertEquals(1, f.service.reply(SENDER, "again"));
        assertEquals("NewName", f.deliveries.getLast().receiver().name());
        assertEquals(2, f.deliveries.getLast().message().id());
    }

    @Test
    void offlineDialogUsesFullUuidEvenWhenLabelMatchesAnotherOnlinePlayer() {
        Fixture f = new Fixture();
        f.players.remove(RECEIVER);
        String prefix = RECEIVER.toString().substring(0, 8);
        UUID impostor = UUID.randomUUID();
        f.players.put(impostor, new Session(impostor, prefix, 7));
        f.known = new KnownPlayer(RECEIVER, "Steve");
        assertEquals(1, f.service.send(SENDER, RECEIVER, prefix, "private", true));
        var saved = f.saved.getFirst();
        assertEquals(RECEIVER, saved.receiverUuid());
        assertEquals("Steve", saved.receiverName());
        assertNull(f.deliveries.getFirst().receiver());
        assertNotEquals(impostor, saved.receiverUuid());
    }

    @Test
    void unknownOfflineUuidCannotCreateAnAccountFromTheUiLabel() {
        Fixture f = new Fixture();
        f.players.remove(RECEIVER);
        assertEquals(1, f.service.send(SENDER, RECEIVER, "UntrustedName", "private", true));
        assertTrue(f.saved.isEmpty());
        assertEquals(List.of(Notice.PLAYER_NOT_FOUND), f.notices);
    }

    @Test
    void senderReconnectBeforeAuthorizationCannotPersistOldRequest() {
        Fixture f = new Fixture();
        f.nextLookup = new CompletableFuture<>();
        var lookup = f.nextLookup;
        f.send("hello");
        f.players.put(SENDER, new Session(SENDER, "Alex", 3));
        lookup.complete(false);
        assertTrue(f.saved.isEmpty());
        assertTrue(f.deliveries.isEmpty());
    }

    @Test
    void receiverReconnectDuringAuthorizationKeepsMessageUnreadWithoutLiveDelivery() {
        Fixture f = new Fixture();
        f.nextLookup = new CompletableFuture<>();
        var lookup = f.nextLookup;
        f.send("hello");
        f.players.put(RECEIVER, new Session(RECEIVER, "Steve", 3));
        lookup.complete(false);
        assertNull(f.deliveries.getFirst().receiver());
        assertNull(f.saved.getFirst().readAt());
    }

    @Test
    void permissionRevokedDuringPersistencePreventsDeliveryAndDiscardsMessage() {
        Fixture f = new Fixture();
        f.nextSave = new CompletableFuture<>();
        f.send("hello");
        f.denied.add("dmmessenger.private.send");
        f.nextSave.complete(f.saved.getFirst());
        assertTrue(f.deliveries.isEmpty());
        assertEquals(List.of(1L), f.discarded);
        assertEquals(List.of(Notice.NO_PERMISSION), f.notices);
    }

    @Test
    void ignoresStaleAuthorizationWhenRecipientTogglesIgnore() {
        Fixture f = new Fixture();
        f.nextLookup = new CompletableFuture<>();
        var originalLookup = f.nextLookup;
        f.send("hello");
        assertEquals(1, f.service.toggleIgnore(RECEIVER, "Alex"));
        originalLookup.complete(false);
        assertEquals(List.of(Notice.IGNORE_ADDED, Notice.IGNORED), f.notices);
        assertTrue(f.saved.isEmpty());
    }

    @Test
    void pendingDisableBlocksDeliveryAndFailedWriteRestoresSetting() {
        Fixture f = new Fixture();
        f.nextSave = new CompletableFuture<>();
        f.nextSetting = new CompletableFuture<>();
        f.send("hello");
        assertEquals(1, f.service.toggleMessages(RECEIVER));
        f.nextSave.complete(f.saved.getFirst());
        assertEquals(List.of(1L), f.discarded);
        assertTrue(f.deliveries.isEmpty());

        f.nextSetting.completeExceptionally(new IllegalStateException("test write failed"));
        assertEquals(List.of(Notice.TARGET_DISABLED, Notice.TOGGLE_FAILED), f.notices);
        f.nextSave = null;
        assertEquals(1, f.send("again"));
        assertEquals("again", f.deliveries.getFirst().message().body());
    }

    @Test
    void validatesTextAndSharesRequestBudgetWithChat() {
        Fixture f = new Fixture();
        assertEquals(0, f.send("bad\nmessage"));
        assertEquals(0, f.send("x".repeat(501)));
        assertEquals(0, f.lookups);
        for (int i = 0; i < 5; i++) assertTrue(f.guard.allow(SENDER, RequestGuard.Action.CHAT));
        assertEquals(0, f.send("hello"));
        assertEquals(List.of(Notice.THROTTLED), f.notices);
    }

    private record Delivery(Session receiver, SavedMessage message) { }

    private static final class Fixture implements PrivateMessagePlatform {
        final Map<UUID, Session> players = new HashMap<>(Map.of(
                SENDER, new Session(SENDER, "Alex", 1), RECEIVER, new Session(RECEIVER, "Steve", 2)));
        final Set<String> denied = new HashSet<>();
        final Set<String> bypasses = new HashSet<>();
        final List<Notice> notices = new ArrayList<>();
        final List<SavedMessage> saved = new ArrayList<>();
        final List<Long> discarded = new ArrayList<>();
        final List<Delivery> deliveries = new ArrayList<>();
        final ConfigSnapshot config = new ConfigSnapshot(null, Map.of(), List.of(), Map.of(), Map.of(), Map.of());
        final RequestGuard guard = new RequestGuard(config.security(), () -> 0);
        final PrivateMessageService service = new PrivateMessageService(() -> config,
                fake(MessengerRepository.class, this::messages), fake(ModerationRepository.class, this::moderation),
                guard, this);
        int lookups;
        int muteNotices;
        boolean ignored;
        ActiveMute mute;
        KnownPlayer known;
        CompletableFuture<Boolean> nextLookup;
        CompletableFuture<SavedMessage> nextSave;
        CompletableFuture<Void> nextSetting;

        int send(String body) {
            return service.send(SENDER, RECEIVER, "Steve", body, true);
        }

        private Object messages(String method, Object[] args) {
            return switch (method) {
                case "findKnownPlayer" -> CompletableFuture.completedFuture(known);
                case "saveMessage" -> {
                    assertEquals(false, args[6]);
                    SavedMessage message = new SavedMessage(saved.size() + 1L, (UUID) args[0], (String) args[1],
                            (UUID) args[2], (String) args[3], (String) args[4], null, 0, 100, null);
                    saved.add(message);
                    yield nextSave == null ? CompletableFuture.completedFuture(message) : nextSave;
                }
                case "deletePrivateMessageForAll" -> {
                    discarded.add((Long) args[1]);
                    yield CompletableFuture.completedFuture(RECEIVER);
                }
                case "setPmEnabled" -> nextSetting == null ? CompletableFuture.completedFuture(null) : nextSetting;
                default -> throw new AssertionError(method);
            };
        }

        private Object moderation(String method, Object[] args) {
            return switch (method) {
                case "isIgnored" -> {
                    lookups++;
                    var future = nextLookup;
                    nextLookup = null;
                    yield future == null ? CompletableFuture.completedFuture(ignored) : future;
                }
                case "toggleIgnore" -> CompletableFuture.completedFuture(ignored = !ignored);
                default -> throw new AssertionError(method);
            };
        }

        @Override public Session player(UUID uuid) { return players.get(uuid); }
        @Override public Session onlinePlayer(String name) {
            return players.values().stream().filter(player -> player.name().equalsIgnoreCase(name)).findFirst().orElse(null);
        }
        @Override public boolean active() { return true; }
        @Override public boolean allowed(UUID uuid, String permission) {
            return permission.contains("bypass") ? bypasses.contains(permission) : !denied.contains(permission);
        }
        @Override public ActiveMute activeMute(UUID uuid) { return mute; }
        @Override public void execute(Runnable action) { action.run(); }
        @Override public void notice(UUID recipient, Notice notice, String targetName, Throwable error) { notices.add(notice); }
        @Override public void muted(UUID recipient, ActiveMute mute) { muteNotices++; }
        @Override public void delivered(Session sender, Session receiver, SavedMessage message, boolean fromGui) {
            deliveries.add(new Delivery(receiver, message));
        }
    }

    private static <T> T fake(Class<T> type, BiFunction<String, Object[], Object> handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> handler.apply(method.getName(), args)));
    }
}
