package dmmessenger.messenger;

import dmmessenger.chat.EmojiCatalog;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.format.FormattingPermissions;
import dmmessenger.messenger.MessengerRepository.KnownPlayer;
import dmmessenger.messenger.MessengerRepository.SavedMessage;
import dmmessenger.messenger.PrivateMessagePlatform.Notice;
import dmmessenger.messenger.PrivateMessagePlatform.Session;
import dmmessenger.moderation.ModerationRepository;
import dmmessenger.security.InputRules;
import dmmessenger.security.RequestGuard;
import dmmessenger.security.RequestGuard.Action;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Private message policy and asynchronous send flow shared by server platforms. */
public final class PrivateMessageService {
    private static final String SEND = "dmmessenger.private.send";
    private static final String TOGGLE = "dmmessenger.private.toggle";
    private static final String IGNORE = "dmmessenger.ignore.use";

    private final Supplier<ConfigSnapshot> config;
    private final MessengerRepository messages;
    private final ModerationRepository moderation;
    private final RequestGuard guard;
    private final PrivateMessagePlatform platform;
    private final Map<UUID, KnownPlayer> replyPeers = new HashMap<>();
    private final Map<UUID, PmSetting> settings = new HashMap<>();
    private final Map<IgnorePair, IgnoreState> ignoreStates = new HashMap<>();

    private record IgnorePair(UUID owner, UUID peer) { }

    private static final class IgnoreState {
        private int checks;
        private long revision;
        private CompletableFuture<Boolean> pending;
    }

    private static final class PmSetting {
        private boolean requested;
        private boolean persisted;
        private long revision;

        private PmSetting(boolean enabled) {
            requested = enabled;
            persisted = enabled;
        }
    }

    public PrivateMessageService(Supplier<ConfigSnapshot> config, MessengerRepository messages,
                                 ModerationRepository moderation, RequestGuard guard,
                                 PrivateMessagePlatform platform) {
        this.config = config;
        this.messages = messages;
        this.moderation = moderation;
        this.guard = guard;
        this.platform = platform;
    }

    /** Initialize settings before accepting requests. Subsequent calls run on the platform thread. */
    public void loadSettings(Map<UUID, Boolean> loaded) {
        loaded.forEach((uuid, enabled) -> settings.put(uuid, new PmSetting(enabled)));
    }

    public int send(UUID sender, String targetName, String message) {
        if (!InputRules.text(targetName, InputRules.MAX_TARGET, false)) return 0;
        Session session = startText(sender, message, false);
        if (session == null) return 0;
        String name = targetName.trim();
        Session online = platform.onlinePlayer(name);
        if (online != null) return sendText(session, new KnownPlayer(online.uuid(), online.name()), message, false);
        KnownPlayer cached = platform.cachedPlayer(name);
        if (cached != null) return sendText(session, cached, message, false);
        if (!takeText(sender, message)) return 0;
        onServer(messages.findKnownPlayer(name), (target, error) -> {
            if (!sameSession(session)) return;
            if (error != null) platform.notice(sender, Notice.SEND_FAILED, name, error);
            else if (target == null) platform.notice(sender, Notice.PLAYER_NOT_FOUND, name, null);
            else if (validText(message) && senderAllowed(sender, false) && recipientAllowed(sender, target)) {
                routeText(session, target, message, false);
            }
        });
        return 1;
    }

    public int send(UUID sender, UUID target, String targetName, String message, boolean fromGui) {
        if (target == null || !InputRules.text(targetName, InputRules.MAX_TARGET, false)) return 0;
        Session session = startText(sender, message, fromGui);
        return session == null ? 0 : sendText(session, new KnownPlayer(target, targetName), message, fromGui);
    }

    public int reply(UUID sender, String message) {
        Session session = startText(sender, message, false);
        if (session == null) return 0;
        KnownPlayer target = replyPeers.get(sender);
        if (target == null) {
            platform.notice(sender, Notice.NO_REPLY, null, null);
            return 0;
        }
        return sendText(session, target, message, false);
    }

    /** The caller validates voice data and reserves its upload budget before entering private routing. */
    public int sendVoice(UUID sender, UUID target, String targetName, String body, int durationMs,
                         BooleanSupplier uploadAllowed, Supplier<CompletableFuture<Long>> prepare) {
        if (target == null || !InputRules.text(targetName, InputRules.MAX_TARGET, false)) return 0;
        Session session = current(sender);
        BooleanSupplier voiceAllowed = () -> VoiceRoutingPolicy.enabled(config.get()) && uploadAllowed.getAsBoolean();
        if (session == null || !voiceAllowed.getAsBoolean()) return 0;
        return sendTo(session, new KnownPlayer(target, targetName), true, (peer, finish) ->
                onServer(prepare.get(), (voiceId, error) -> {
                    if (!sameSession(session)) return;
                    if (error != null || voiceId == null) {
                        platform.notice(sender, Notice.SAVE_FAILED, peer.name(), error);
                        return;
                    }
                    checkIgnore(session, peer, true, permitted -> {
                        if (!permitted || !voiceAllowed.getAsBoolean()) return;
                        finish.accept(messages.saveMessage(sender, session.name(), peer.uuid(), peer.name(),
                                body, voiceId, durationMs, false));
                    });
                }), voiceAllowed);
    }

    public int toggleMessages(UUID uuid) {
        Session session = current(uuid);
        if (session == null || !allowed(uuid, TOGGLE) || !takeBudget(uuid, Action.GROUP_WRITE)) return 0;
        PmSetting setting = settings.computeIfAbsent(uuid, ignored -> new PmSetting(true));
        boolean enabled = !setting.requested;
        setting.requested = enabled;
        long revision = ++setting.revision;
        onServer(messages.setPmEnabled(uuid, session.name(), enabled), (unused, error) -> {
            if (error == null) setting.persisted = enabled;
            if (revision == setting.revision) setting.requested = setting.persisted;
            if (!sameSession(session) || !platform.allowed(uuid, TOGGLE)) return;
            Notice notice = error != null ? Notice.TOGGLE_FAILED : enabled ? Notice.TOGGLE_ENABLED : Notice.TOGGLE_DISABLED;
            platform.notice(uuid, notice, null, error);
        });
        return 1;
    }

    public int toggleIgnore(UUID uuid, String targetName) {
        Session session = current(uuid);
        if (session == null || !InputRules.text(targetName, InputRules.MAX_TARGET, false)
                || !allowed(uuid, IGNORE) || !takeBudget(uuid, Action.GROUP_WRITE)) return 0;
        Session target = platform.onlinePlayer(targetName.trim());
        if (target == null) {
            platform.notice(uuid, Notice.PLAYER_OFFLINE, targetName, null);
            return 0;
        }
        if (uuid.equals(target.uuid())) {
            platform.notice(uuid, Notice.SELF_IGNORE, target.name(), null);
            return 0;
        }
        IgnorePair pair = new IgnorePair(uuid, target.uuid());
        IgnoreState state = ignoreStates.computeIfAbsent(pair, ignored -> new IgnoreState());
        state.revision++;
        CompletableFuture<Boolean> change = moderation.toggleIgnore(uuid, target.uuid());
        state.pending = change;
        onServer(change, (added, error) -> {
            if (state.pending == change) state.pending = null;
            clearIgnoreState(pair, state);
            if (error == null && added != null) platform.ignoreChanged(uuid, target.uuid());
            if (!sameSession(session) || !platform.allowed(uuid, IGNORE)) return;
            Notice notice = error != null || added == null ? Notice.IGNORE_FAILED
                    : added ? Notice.IGNORE_ADDED : Notice.IGNORE_REMOVED;
            platform.notice(uuid, notice, target.name(), error);
        });
        return 1;
    }

    private Session startText(UUID sender, String message, boolean fromGui) {
        Session session = current(sender);
        return session != null && validText(message) && senderAllowed(sender, fromGui)
                && takeBudget(sender, Action.CHAT) && formatAllowed(sender, message) ? session : null;
    }

    private boolean validText(String message) {
        ConfigSnapshot snapshot = config.get();
        return InputRules.text(message, Math.min(snapshot.messenger().maxMessageLength(),
                snapshot.security().limits().maxTextLength()), false);
    }

    private int sendText(Session sender, KnownPlayer target, String message, boolean fromGui) {
        if (!recipientAllowed(sender.uuid(), target) || !takeText(sender.uuid(), message)) return 0;
        routeText(sender, target, message, fromGui);
        return 1;
    }

    private void routeText(Session sender, KnownPlayer target, String message, boolean fromGui) {
        String body = EmojiCatalog.replaceAliases(message).trim();
        resolveTarget(sender, target.uuid(), exact -> sendResolved(sender, exact, fromGui,
                (peer, finish) -> finish.accept(messages.saveMessage(sender.uuid(), sender.name(),
                        peer.uuid(), peer.name(), body, null, false)), () -> formatAllowed(sender.uuid(), body)));
    }

    private int sendTo(Session sender, KnownPlayer target, boolean fromGui,
                       BiConsumer<KnownPlayer, Consumer<CompletableFuture<SavedMessage>>> persist,
                       BooleanSupplier contentAllowed) {
        if (!senderAllowed(sender.uuid(), fromGui) || !recipientAllowed(sender.uuid(), target)) return 0;
        resolveTarget(sender, target.uuid(), exact -> sendResolved(sender, exact, fromGui, persist, contentAllowed));
        return 1;
    }

    /** A UI label is never an identity source. Resolve offline names using the full UUID. */
    private void resolveTarget(Session sender, UUID uuid, Consumer<KnownPlayer> resolved) {
        Session online = current(uuid);
        if (online != null) { resolved.accept(new KnownPlayer(uuid, online.name())); return; }
        onServer(messages.findKnownPlayer(uuid), (stored, error) -> {
            if (!sameSession(sender)) return;
            if (error != null) { platform.notice(sender.uuid(), Notice.SEND_FAILED, null, error); return; }
            KnownPlayer target = stored == null ? platform.cachedPlayer(uuid) : stored;
            if (target == null || !uuid.equals(target.uuid()) || target.name() == null
                    || !target.name().matches("[A-Za-z0-9_]{1,16}")) {
                platform.notice(sender.uuid(), Notice.PLAYER_NOT_FOUND, uuid.toString(), null);
                return;
            }
            resolved.accept(target);
        });
    }

    private void sendResolved(Session sender, KnownPlayer target, boolean fromGui,
                              BiConsumer<KnownPlayer, Consumer<CompletableFuture<SavedMessage>>> persist,
                              BooleanSupplier contentAllowed) {
        if (!sameSession(sender) || !senderAllowed(sender.uuid(), fromGui) || !recipientAllowed(sender.uuid(), target)) return;
        Session receiver = current(target.uuid());
        KnownPlayer exact = receiver == null ? target : new KnownPlayer(receiver.uuid(), receiver.name());
        checkIgnore(sender, exact, fromGui, permitted -> {
            if (!permitted || !contentAllowed.getAsBoolean()) return;
            persist.accept(exact, task -> onServer(task, (saved, error) -> {
                if (!sameSession(sender)) {
                    if (saved != null && saved.voiceId() != null) discard(sender, saved);
                    return;
                }
                if (error != null || saved == null) {
                    platform.notice(sender.uuid(), Notice.SAVE_FAILED, exact.name(), error);
                    return;
                }
                checkIgnore(sender, exact, fromGui, stillPermitted -> {
                    if (!stillPermitted || !contentAllowed.getAsBoolean()) {
                        if (sameSession(sender) || saved.voiceId() != null) discard(sender, saved);
                        return;
                    }
                    replyPeers.put(sender.uuid(), exact);
                    replyPeers.put(exact.uuid(), new KnownPlayer(sender.uuid(), sender.name()));
                    platform.delivered(sender, sameSession(receiver) ? receiver : null, saved, fromGui);
                });
            }));
        });
    }

    private void checkIgnore(Session sender, KnownPlayer target, boolean fromGui, Consumer<Boolean> result) {
        if (!sameSession(sender)) { result.accept(false); return; }
        if (!senderAllowed(sender.uuid(), fromGui) || !recipientAllowed(sender.uuid(), target)) {
            result.accept(false);
            return;
        }
        IgnorePair pair = new IgnorePair(target.uuid(), sender.uuid());
        IgnoreState state = ignoreStates.computeIfAbsent(pair, ignored -> new IgnoreState());
        long revision = state.revision;
        state.checks++;
        CompletableFuture<Boolean> lookup = state.pending == null
                ? moderation.isIgnored(pair.owner(), pair.peer()) : state.pending;
        onServer(lookup, (ignored, error) -> {
            state.checks--;
            clearIgnoreState(pair, state);
            if (!sameSession(sender)) { result.accept(false); return; }
            if (!senderAllowed(sender.uuid(), fromGui) || !recipientAllowed(sender.uuid(), target)) {
                result.accept(false);
                return;
            }
            if (state.revision != revision) {
                checkIgnore(sender, target, fromGui, result);
                return;
            }
            if (error != null || ignored == null) {
                platform.notice(sender.uuid(), Notice.SEND_FAILED, target.name(), error);
                result.accept(false);
                return;
            }
            boolean permitted = !ignored || platform.allowed(sender.uuid(), "dmmessenger.private.bypass.ignore");
            if (!permitted) platform.notice(sender.uuid(), Notice.IGNORED, target.name(), null);
            result.accept(permitted);
        });
    }

    private void clearIgnoreState(IgnorePair pair, IgnoreState state) {
        if (state.checks == 0 && state.pending == null) ignoreStates.remove(pair, state);
    }

    private void discard(Session sender, SavedMessage message) {
        onServer(messages.deletePrivateMessageForAll(message.senderUuid(), message.id()), (peer, error) -> {
            if (error != null && sameSession(sender)) {
                platform.notice(sender.uuid(), Notice.SAVE_FAILED, message.receiverName(), error);
            }
        });
    }

    private boolean senderAllowed(UUID sender, boolean fromGui) {
        ConfigSnapshot snapshot = config.get();
        var channel = snapshot.channels().get("private");
        if ((channel != null && !channel.enabled()) || (fromGui && !snapshot.messenger().enabled())) {
            platform.notice(sender, Notice.CHANNEL_DISABLED, null, null);
            return false;
        }
        if (!allowed(sender, SEND) || (channel != null && !allowed(sender, channel.sendPermission()))) return false;
        var mute = platform.activeMute(sender);
        if (mute != null && !platform.allowed(sender, "dmmessenger.mute.bypass")) {
            platform.muted(sender, mute);
            return false;
        }
        return true;
    }

    private boolean recipientAllowed(UUID sender, KnownPlayer target) {
        if (sender.equals(target.uuid())) {
            platform.notice(sender, Notice.SELF_MESSAGE, target.name(), null);
            return false;
        }
        PmSetting setting = settings.get(target.uuid());
        if (setting != null && (!setting.requested || !setting.persisted)
                && !platform.allowed(sender, "dmmessenger.private.bypass.toggle")) {
            platform.notice(sender, Notice.TARGET_DISABLED, target.name(), null);
            return false;
        }
        return true;
    }

    private boolean allowed(UUID uuid, String permission) {
        if (platform.allowed(uuid, permission)) return true;
        platform.notice(uuid, Notice.NO_PERMISSION, null, null);
        return false;
    }

    private boolean formatAllowed(UUID sender, String body) {
        String missing = FormattingPermissions.missing(body, FormattingPermissions.Scope.MESSAGE,
                node -> platform.allowed(sender, node));
        if (missing == null) return true;
        platform.notice(sender, Notice.FORMAT_NO_PERMISSION, missing, null);
        return false;
    }

    private boolean takeBudget(UUID uuid, Action action) {
        if (guard.allow(uuid, action)) return true;
        if (guard.shouldNotify(uuid)) platform.notice(uuid, Notice.THROTTLED, null, null);
        return false;
    }

    private boolean takeText(UUID uuid, String message) {
        if (guard.allowText(uuid, message)) return true;
        if (guard.shouldNotify(uuid)) platform.notice(uuid, Notice.REPEATED_TEXT, null, null);
        return false;
    }

    private Session current(UUID uuid) {
        return platform.active() ? platform.player(uuid) : null;
    }

    private boolean sameSession(Session original) {
        if (original == null) return false;
        Session now = current(original.uuid());
        return now != null && now.sessionId() == original.sessionId();
    }

    private <T> void onServer(CompletableFuture<T> task, BiConsumer<T, Throwable> finish) {
        task.whenComplete((value, error) -> platform.execute(() -> {
            if (platform.active()) finish.accept(value, error);
        }));
    }
}
