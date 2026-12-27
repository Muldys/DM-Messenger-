package dmmessenger.paper;

import dmmessenger.groups.GroupRepository;
import dmmessenger.protocol.CallMessages;
import dmmessenger.security.RequestGuard;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import dmmessenger.voice.call.*;
import dmmessenger.voice.plasmo.PlasmoVoiceServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;

/** Main-thread voice-channel composition. Database completions are revision- and session-checked. */
final class PaperCalls implements AutoCloseable {
    private record Pair(UUID first, UUID second) {
        static Pair of(UUID a, UUID b) { return a.compareTo(b) < 0 ? new Pair(a, b) : new Pair(b, a); }
        boolean contains(UUID id) { return first.equals(id) || second.equals(id); }
    }
    private record Flags(boolean muted, boolean deafened) { }
    private record Completion(Runnable ready, Runnable unavailable) {
        void finish(boolean current) { if (current) ready.run(); else unavailable.run(); }
    }
    private final PaperRuntime runtime;
    private final LiveVoiceHub hub;
    private final BiPredicate<UUID, UUID> voiceReady;
    private final CallVoiceCoordinator coordinator;
    private final Map<UUID, PlasmoVoiceServer.Player> online = new HashMap<>();
    private final Map<UUID, Flags> flags = new HashMap<>();
    private final Map<Pair, Boolean> pairs = new HashMap<>();
    private final Map<Pair, Long> pairRevisions = new HashMap<>();
    private final Map<Pair, CompletableFuture<Boolean>> pairLoads = new HashMap<>();
    private final Map<Pair, List<Completion>> pairWaiters = new HashMap<>();
    private final Map<Long, GroupRepository.GroupDetails> groups = new HashMap<>();
    private final Map<Long, Long> groupRevisions = new HashMap<>();
    private final Set<Long> groupLoads = new HashSet<>();
    private final Map<Long, List<Completion>> groupWaiters = new HashMap<>();
    private final Map<UUID, Long> actionRevisions = new HashMap<>();
    private final Map<UUID, CallMessages.CallSnapshot> sent = new HashMap<>();
    private final Map<UUID, String> terminalReasons = new HashMap<>();
    private Set<Pair> established = Set.of();
    private Set<UUID> privateAllowed = Set.of(), groupsAllowed = Set.of();
    private Map<UUID, CallSessionService.PlayerAccess> access = Map.of();
    private Map<UUID, CallSessionService.Invitation> previousInvitations = Map.of();
    private boolean closed;
    private int tick;

    PaperCalls(PaperRuntime runtime, LiveVoiceHub hub, BiPredicate<UUID, UUID> voiceReady) {
        this.runtime = runtime; this.hub = hub; this.voiceReady = voiceReady;
        coordinator = new CallVoiceCoordinator(hub, System::nanoTime, this::authorized);
    }

    void tick(Collection<PlasmoVoiceServer.Player> players) {
        if (closed) return;
        tick++;
        var next = new HashMap<UUID, PlasmoVoiceServer.Player>();
        for (var player : players) next.put(player.session().playerId(), player);
        for (var old : List.copyOf(online.values())) {
            var fresh = next.get(old.session().playerId());
            if (fresh == null || !fresh.session().sessionId().equals(old.session().sessionId())) {
                UUID id = old.session().playerId();
                for (var call : coordinator.snapshot().values()) if (call.participants().containsKey(id)) terminalReasons.put(call.id(), "DISCONNECTED");
                coordinator.disconnect(id, old.session().sessionId());
                flags.remove(id); sent.remove(id); actionRevisions.remove(id);
                pairs.keySet().removeIf(pair -> pair.contains(id) && !established.contains(pair));
                pairRevisions.replaceAll((pair, revision) -> pair.contains(id) ? revision + 1 : revision);
            }
        }
        online.clear(); online.putAll(next);
        publish(); coordinator.tick(); flush(Map.of());
        if (tick % 40 == 0) {
            for (var call : coordinator.snapshot().values()) {
                if (call.kind() == VoiceConversation.Kind.PRIVATE) {
                    UUID member = call.participants().keySet().iterator().next();
                    UUID peer = coordinator.privatePeer(call.id(), member);
                    if (peer != null) loadPair(Pair.of(member, peer), () -> { });
                } else if (call.kind() == VoiceConversation.Kind.GROUP) loadGroup(call.groupId(), () -> { });
            }
        }
        trim();
    }

    void ready(Player player) { if (runtime.callCapability(player.getUniqueId())) sendCurrent(player.getUniqueId(), ""); }

    void handle(Player actor, CallMessages.CallAction action) {
        if (closed || !runtime.current(actor) || !runtime.callCapability(actor.getUniqueId())) return;
        UUID id = actor.getUniqueId();
        if (!runtime.guard().allow(id, RequestGuard.Action.READ)) { sendCurrent(id, "THROTTLED"); return; }
        long revision = actionRevisions.merge(id, 1L, Long::sum);
        var current = online.get(id);
        if (current == null) { sendCurrent(id, "UNAVAILABLE"); return; }
        UUID session = current.session().sessionId();
        switch (action.action()) {
            case INVITE, ACCEPT, DECLINE, SET_CALLS_ALLOWED -> { sendCurrent(id, "FORBIDDEN"); return; }
            case JOIN_PRIVATE -> {
                if (!runtime.allowed(actor, "dmmessenger.private.send")) { sendCurrent(id, "FORBIDDEN"); return; }
                UUID target = action.targetPlayer();
                if (target.equals(id)) { sendCurrent(id, "INVALID_TARGET"); return; }
                if (!online.containsKey(target) || !runtime.callCapability(target)) { sendCurrent(id, "UNAVAILABLE"); return; }
                Pair pair = Pair.of(id, target);
                loadPair(pair, () -> {
                    if (!sameAction(actor, session, revision)) return;
                    publish(); result(id, coordinator.joinPrivate(id, session, target));
                }, () -> { if (sameAction(actor, session, revision)) sendCurrent(id, "UNAVAILABLE"); });
            }
            case JOIN_ROOM -> {
                if (!runtime.allowed(actor, "dmmessenger.groups.use")) { sendCurrent(id, "FORBIDDEN"); return; }
                loadGroup(action.groupId(), () -> {
                    if (!sameAction(actor, session, revision)) return;
                    publish(); result(id, coordinator.joinGroup(id, session, action.groupId()));
                }, () -> { if (sameAction(actor, session, revision)) sendCurrent(id, "UNAVAILABLE"); });
            }
            case JOIN_CHANNEL -> {
                publish(); result(id, coordinator.joinChannel(id, session, action.channelKey()));
            }
            default -> {
                publish();
                var active = coordinator.snapshot().get(action.conversationId());
                var invite = coordinator.snapshotInvitations().get(action.conversationId());
                if (active == null && invite == null) { sendCurrent(id, "NOT_FOUND"); return; }
                CallSessionService.Result outcome;
                switch (action.action()) {
                    case END -> {
                        outcome = coordinator.end(id, session, action.conversationId());
                        if (outcome.code() == CallSessionService.Code.OK) terminalReasons.put(action.conversationId(), "ENDED");
                    }
                    case LEAVE_ROOM -> {
                        if (active == null || active.kind() != VoiceConversation.Kind.GROUP || !owns(active, id, session)) {
                            sendCurrent(id, "FORBIDDEN"); return;
                        }
                        outcome = coordinator.leave(id, session); terminalReasons.put(active.id(), "ENDED");
                    }
                    case LEAVE_CHANNEL -> {
                        if (active == null || active.kind() != VoiceConversation.Kind.CHANNEL || !owns(active, id, session)) {
                            sendCurrent(id, "FORBIDDEN"); return;
                        }
                        outcome = coordinator.leave(id, session); terminalReasons.put(active.id(), "ENDED");
                    }
                    case KICK -> {
                        if (active == null || active.kind() != VoiceConversation.Kind.GROUP || !owns(active, id, session)) {
                            sendCurrent(id, "FORBIDDEN"); return;
                        }
                        outcome = coordinator.kick(id, session, active.groupId(), action.targetPlayer());
                        if (outcome.code() == CallSessionService.Code.OK) terminalReasons.put(active.id(), "MEMBERSHIP_CHANGED");
                    }
                    case SET_MUTE, SET_DEAFEN -> {
                        if (active == null || !owns(active, id, session)) { sendCurrent(id, "FORBIDDEN"); return; }
                        if (id.equals(action.targetPlayer())) {
                            var old = flags.getOrDefault(id, new Flags(false, false));
                            flags.put(id, action.action() == CallMessages.Action.SET_MUTE
                                    ? new Flags(action.value(), old.deafened()) : new Flags(old.muted(), action.value()));
                            publish(); outcome = new CallSessionService.Result(CallSessionService.Code.OK, active.id());
                        } else if (action.action() == CallMessages.Action.SET_MUTE && active.kind() == VoiceConversation.Kind.GROUP)
                            outcome = coordinator.muteGroup(id, session, active.groupId(), action.targetPlayer(), action.value());
                        else { sendCurrent(id, "FORBIDDEN"); return; }
                    }
                    default -> { sendCurrent(id, "FORBIDDEN"); return; }
                }
                result(id, outcome);
            }
        }
    }

    private void result(UUID actor, CallSessionService.Result result) {
        flush(result.code() == CallSessionService.Code.OK ? Map.of() : Map.of(actor, result.code().name()));
        // Even a no-op successful join is an acknowledgement for client transition state.
        if (result.code() == CallSessionService.Code.OK) sendCurrent(actor, "");
    }
    private boolean sameAction(Player player, UUID session, long revision) {
        var current = online.get(player.getUniqueId());
        return !closed && runtime.current(player) && runtime.callCapability(player.getUniqueId()) && current != null
                && current.session().sessionId().equals(session) && actionRevisions.getOrDefault(player.getUniqueId(), 0L) == revision;
    }
    private boolean samePlayers(Pair pair, UUID firstSession, UUID secondSession) {
        var first = online.get(pair.first()); var second = online.get(pair.second());
        return first != null && second != null && first.session().sessionId().equals(firstSession) && second.session().sessionId().equals(secondSession);
    }
    private boolean authorized(UUID caller, UUID target) {
        Pair pair = Pair.of(caller, target);
        // A joined participant may keep waiting after the peer disconnects using the last checked pair policy.
        // Creating/joining a channel still requires an online authenticated peer and a fresh policy load.
        return (privateAllowed.contains(caller) || !online.containsKey(caller) && established.contains(pair))
                && (privateAllowed.contains(target) || !online.containsKey(target) && established.contains(pair))
                && Boolean.TRUE.equals(pairs.get(pair));
    }
    private void publish() {
        var facts = new HashMap<UUID, CallSessionService.PlayerAccess>();
        var privatePermissions = new HashSet<UUID>(); var groupPermissions = new HashSet<UUID>();
        var channelPermissions = Map.of("general", new HashMap<UUID, CallSessionService.ChannelPermissions>(),
                "admin", new HashMap<UUID, CallSessionService.ChannelPermissions>());
        var config = runtime.config();
        for (var entry : online.entrySet()) {
            UUID id = entry.getKey(); LiveVoiceSession game = entry.getValue().session();
            var source = hub.sourceForPlayer(id);
            var policy = source == null ? game : source.session();
            var local = flags.getOrDefault(id, new Flags(false, false));
            Player player = Bukkit.getPlayer(id);
            boolean present = runtime.current(player);
            boolean privatePermission = present && runtime.allowed(player, "dmmessenger.private.send");
            boolean groupPermission = present && runtime.allowed(player, "dmmessenger.groups.use");
            if (privatePermission) privatePermissions.add(id);
            if (groupPermission) groupPermissions.add(id);
            boolean sharedPermission = false;
            for (var channel : channelPermissions.entrySet()) {
                var permissions = present ? SharedVoicePolicy.permissions(config, channel.getKey(), game.world(),
                        node -> runtime.allowed(player, node)) : new CallSessionService.ChannelPermissions(false, false);
                channel.getValue().put(id, permissions); sharedPermission |= permissions.accessible();
            }
            boolean ready = runtime.current(player) && runtime.callCapability(id)
                    && voiceReady.test(id, game.sessionId());
            facts.put(id, new CallSessionService.PlayerAccess(id, game.sessionId(), ready,
                    present && (privatePermission || groupPermission || sharedPermission)
                            && (runtime.allowed(player, "dmmessenger.voice.send") || runtime.allowed(player, "dmmessenger.voice.receive")),
                    policy.canSend(), policy.canReceive(), policy.muted() || local.muted() || policy.deafened() || local.deafened(),
                    policy.deafened() || local.deafened()));
        }
        access = Map.copyOf(facts);
        privateAllowed = Set.copyOf(privatePermissions); groupsAllowed = Set.copyOf(groupPermissions);
        coordinator.publish(facts.values(), groups.values().stream().map(this::groupAccess).toList(),
                channelPermissions.entrySet().stream().map(entry -> new CallSessionService.ChannelAccess(entry.getKey(), entry.getValue())).toList());
    }
    private CallSessionService.GroupAccess groupAccess(GroupRepository.GroupDetails group) {
        var roles = new HashMap<UUID, CallSessionService.Role>();
        for (var member : group.members()) if (groupsAllowed.contains(member.playerUuid())) roles.put(member.playerUuid(), group.ownerUuid().equals(member.playerUuid())
                ? CallSessionService.Role.OWNER : member.moderator() ? CallSessionService.Role.MODERATOR : CallSessionService.Role.MEMBER);
        return new CallSessionService.GroupAccess(group.id(), group.voiceEnabled(), roles);
    }

    private void flush(Map<UUID, String> reasons) {
        var active = coordinator.snapshot(); var invitations = coordinator.snapshotInvitations();
        var establishedPairs = new HashSet<Pair>();
        for (var conversation : active.values()) if (conversation.kind() == VoiceConversation.Kind.PRIVATE) {
            UUID member = conversation.participants().keySet().iterator().next();
            UUID peer = coordinator.privatePeer(conversation.id(), member);
            if (peer != null) establishedPairs.add(Pair.of(member, peer));
        }
        established = Set.copyOf(establishedPairs);
        for (var entry : online.entrySet()) {
            UUID id = entry.getKey(); if (!runtime.callCapability(id)) continue;
            var view = view(id, entry.getValue().session().sessionId(), active, invitations, reasons.getOrDefault(id, ""));
            var old = sent.get(id);
            if (old != null && old.conversationId() != null && old.state() != CallMessages.State.ENDED
                    && (view.conversationId() == null || !view.conversationId().equals(old.conversationId()))) {
                String reason = terminalReasons.getOrDefault(old.conversationId(), "ENDED");
                var oldInvite = previousInvitations.get(old.conversationId());
                if (oldInvite != null && System.nanoTime() - oldInvite.createdAtNanos() >= CallSessionService.Limits.DEFAULTS.invitationTimeoutNanos()) reason = "TIMEOUT";
                var ended = new CallMessages.CallSnapshot(CallMessages.State.ENDED, old.conversationId(), old.groupId(), List.of(), reason,
                        true, null, old.privatePeerId(), old.channelKey());
                runtime.send(id, ended); sent.put(id, ended);
            } else if (!view.equals(old)) { runtime.send(id, view); sent.put(id, view); }
        }
        sent.keySet().retainAll(online.keySet()); terminalReasons.clear(); previousInvitations = invitations;
    }
    private CallMessages.CallSnapshot view(UUID id, UUID session, Map<UUID, VoiceConversation> active,
            Map<UUID, CallSessionService.Invitation> invitations, String reason) {
        return CallSnapshots.forPlayer(id, session, active, invitations, access,
                player -> { var p = online.get(player); return p == null ? player.toString() : p.name(); },
                (group, player) -> {
                    var details = groups.get(group); if (details == null) return CallMessages.Role.MEMBER;
                    if (details.ownerUuid().equals(player)) return CallMessages.Role.OWNER;
                    return details.members().stream().anyMatch(member -> member.playerUuid().equals(player) && member.moderator())
                            ? CallMessages.Role.MODERATOR : CallMessages.Role.MEMBER;
                }, hub::audioScope, coordinator::privatePeer, true, reason);
    }
    private void sendCurrent(UUID id, String reason) {
        if (!runtime.callCapability(id)) return;
        var p = online.get(id);
        var value = p == null ? CallSnapshots.idle(true,
                reason.isEmpty() ? "UNAVAILABLE" : reason) : view(id, p.session().sessionId(), coordinator.snapshot(), coordinator.snapshotInvitations(), reason);
        runtime.send(id, value); sent.put(id, value);
    }
    private static boolean owns(VoiceConversation call, UUID id, UUID session) {
        var self = call.participants().get(id); return self != null && self.sessionId().equals(session);
    }

    void groupChanged(long id, GroupRepository.GroupDetails details) {
        if (closed) return;
        groupRevisions.merge(id, 1L, Long::sum);
        for (var call : coordinator.snapshot().values()) if (call.groupId() == id) terminalReasons.put(call.id(), "MEMBERSHIP_CHANGED");
        if (details != null && details.id() == id) groups.put(id, details); else groups.remove(id);
        publish(); flush(Map.of());
        if (details == null) loadGroup(id, () -> { });
    }
    void ignoreChanged(UUID id, UUID target) {
        if (closed) return;
        Pair pair = Pair.of(id, target);
        pairs.remove(pair); pairRevisions.merge(pair, 1L, Long::sum);
        publish(); flush(Map.of());
    }
    private void loadPair(Pair pair, Runnable done) { loadPair(pair, done, done); }
    private void loadPair(Pair pair, Runnable done, Runnable unavailable) {
        var completion = new Completion(done, unavailable);
        if (pairs.size() + pairLoads.size() >= 1024 && !pairs.containsKey(pair)) { unavailable.run(); return; }
        var a = online.get(pair.first()); var b = online.get(pair.second());
        if (a == null || b == null) { unavailable.run(); return; }
        long revision = pairRevisions.getOrDefault(pair, 0L);
        var existing = pairLoads.get(pair);
        if (existing != null) {
            var waiters = pairWaiters.computeIfAbsent(pair, ignored -> new ArrayList<>());
            if (waiters.size() < 64) waiters.add(completion); else unavailable.run();
            return;
        }
        pairWaiters.put(pair, new ArrayList<>(List.of(completion)));
        UUID sessionA = a.session().sessionId(), sessionB = b.session().sessionId();
        var future = runtime.moderation().isIgnored(pair.first(), pair.second())
                .thenCombine(runtime.moderation().isIgnored(pair.second(), pair.first()), (first, second) -> !first && !second)
                .orTimeout(5, TimeUnit.SECONDS);
        pairLoads.put(pair, future);
        future.whenComplete((allowed, error) -> runtime.execute(() -> {
            if (closed) return;
            pairLoads.remove(pair, future);
            var waiters = pairWaiters.remove(pair);
            if (revision != pairRevisions.getOrDefault(pair, 0L) || !samePlayers(pair, sessionA, sessionB)) {
                if (waiters != null) waiters.forEach(waiter -> waiter.finish(false));
                return;
            }
            if (error == null) pairs.put(pair, Boolean.TRUE.equals(allowed)); else { pairs.remove(pair); runtime.logFailure("Cannot load call ignore policy", error); }
            publish(); flush(Map.of()); if (waiters != null) waiters.forEach(waiter -> waiter.finish(error == null));
        }));
    }
    private void loadGroup(long id, Runnable done) { loadGroup(id, done, done); }
    private void loadGroup(long id, Runnable done, Runnable unavailable) {
        var completion = new Completion(done, unavailable);
        if (groups.size() + groupLoads.size() >= 256 && !groups.containsKey(id)) { unavailable.run(); return; }
        if (!groupLoads.add(id)) {
            var waiters = groupWaiters.computeIfAbsent(id, ignored -> new ArrayList<>());
            if (waiters.size() < 64) waiters.add(completion); else unavailable.run();
            return;
        }
        groupWaiters.put(id, new ArrayList<>(List.of(completion)));
        long revision = groupRevisions.getOrDefault(id, 0L);
        // Independent actions may wait on the same group; each completion still checks its caller revision.
        var future = runtime.groups().getGroupDetails(id).orTimeout(5, TimeUnit.SECONDS);
        future.whenComplete((details, error) -> runtime.execute(() -> {
            groupLoads.remove(id); var waiters = groupWaiters.remove(id);
            if (closed) return;
            if (groupRevisions.getOrDefault(id, 0L) != revision) {
                if (waiters != null) waiters.forEach(waiter -> waiter.finish(false));
                return;
            }
            if (error == null && details != null) groups.put(id, details); else { groups.remove(id); if (error != null) runtime.logFailure("Cannot load call group membership", error); }
            publish(); flush(Map.of()); if (waiters != null) waiters.forEach(waiter -> waiter.finish(error == null));
        }));
    }
    private void trim() {
        pairs.keySet().removeIf(pair -> !established.contains(pair) && (!online.containsKey(pair.first()) || !online.containsKey(pair.second())));
        if (tick % 200 == 0) {
            var usedGroups = new HashSet<Long>();
            for (var call : coordinator.snapshot().values()) if (call.groupId() > 0) usedGroups.add(call.groupId());
            usedGroups.addAll(groupLoads);
            groups.keySet().retainAll(usedGroups); groupRevisions.keySet().retainAll(usedGroups);
            pairRevisions.keySet().removeIf(pair -> !pairs.containsKey(pair) && !pairLoads.containsKey(pair));
        }
    }
    @Override public void close() {
        if (closed) return;
        closed = true; coordinator.publish(List.of(), List.of()); online.clear(); sent.clear();
    }
}
