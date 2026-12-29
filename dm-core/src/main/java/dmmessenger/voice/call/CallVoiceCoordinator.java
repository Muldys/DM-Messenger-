package dmmessenger.voice.call;

import dmmessenger.voice.LiveVoiceHub;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Publishes lifecycle changes before a hub worker can deliver another queued frame. */
public final class CallVoiceCoordinator {
    public java.util.List<UUID> groupJoinOrder(long groupId) { synchronized (hub) { return calls.groupJoinOrder(groupId); } }
    private final LiveVoiceHub hub;
    private final CallSessionService calls;

    /** Authorization is cached/no-IO; the coordinator exclusively owns its lifecycle service. */
    public CallVoiceCoordinator(LiveVoiceHub hub, LongSupplier clock, BiPredicate<UUID, UUID> authorize,
                                CallSessionService.Limits limits) {
        this.hub = Objects.requireNonNull(hub);
        calls = new CallSessionService(clock, authorize, limits);
    }
    public CallVoiceCoordinator(LiveVoiceHub hub, LongSupplier clock, BiPredicate<UUID, UUID> authorize) {
        this(hub, clock, authorize, CallSessionService.Limits.DEFAULTS);
    }

    /** Publish full game positions/sessions to the hub before publishing these cached call facts. */
    public void publish(Collection<CallSessionService.PlayerAccess> players,
                        Collection<CallSessionService.GroupAccess> groups) {
        publish(players, groups, java.util.List.of());
    }
    public void publish(Collection<CallSessionService.PlayerAccess> players,
                        Collection<CallSessionService.GroupAccess> groups, Collection<CallSessionService.ChannelAccess> channels) {
        synchronized (hub) { calls.publish(players, groups, channels); publishAudience(); }
    }
    public CallSessionService.Result invite(UUID actor, UUID session, UUID target) {
        return apply(() -> calls.invite(actor, session, target));
    }
    public CallSessionService.Result joinPrivate(UUID actor, UUID session, UUID target) {
        return apply(() -> calls.joinPrivate(actor, session, target));
    }
    public UUID privatePeer(UUID conversation, UUID viewer) {
        synchronized (hub) { return calls.privatePeer(conversation, viewer); }
    }
    public CallSessionService.Result accept(UUID actor, UUID session, UUID conversation) {
        return apply(() -> calls.accept(actor, session, conversation));
    }
    public CallSessionService.Result decline(UUID actor, UUID session, UUID conversation) {
        return apply(() -> calls.decline(actor, session, conversation));
    }
    public CallSessionService.Result end(UUID actor, UUID session, UUID conversation) {
        return apply(() -> calls.end(actor, session, conversation));
    }
    public CallSessionService.Result joinGroup(UUID actor, UUID session, long group) {
        return apply(() -> calls.joinGroup(actor, session, group));
    }
    public CallSessionService.Result joinChannel(UUID actor, UUID session, String key) {
        return apply(() -> calls.joinChannel(actor, session, key));
    }
    public CallSessionService.Result leave(UUID actor, UUID session) {
        return apply(() -> calls.leave(actor, session));
    }
    public CallSessionService.Result kick(UUID actor, UUID session, long group, UUID target) {
        return apply(() -> calls.kick(actor, session, group, target));
    }
    public CallSessionService.Result muteGroup(UUID actor, UUID session, long group, UUID target, boolean muted) {
        return apply(() -> calls.muteGroup(actor, session, group, target, muted));
    }
    public void disconnect(UUID actor, UUID session) {
        synchronized (hub) { calls.disconnect(actor, session); publishAudience(); }
    }
    /** Run on the platform tick even without a control action, to expire invitations and revoke policy. */
    public void tick() { synchronized (hub) { publishAudience(); } }
    /** Server-only complete snapshot. The platform must filter it to authorized UI recipients. */
    public Map<UUID, VoiceConversation> snapshot() {
        synchronized (hub) {
            var snapshot = calls.snapshot(); hub.publishConversations(snapshot.values()); return snapshot;
        }
    }
    public Map<UUID, CallSessionService.Invitation> snapshotInvitations() {
        synchronized (hub) {
            var snapshot = calls.snapshotInvitations(); publishAudience(); return snapshot;
        }
    }
    private CallSessionService.Result apply(Supplier<CallSessionService.Result> action) {
        synchronized (hub) {
            try { return action.get(); } finally { publishAudience(); }
        }
    }
    private void publishAudience() { hub.publishConversations(calls.snapshot().values()); }
}
