package dmmessenger.voice.call;

import java.util.*;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

/** Bounded, transient call lifecycle. Adapters publish current facts; no database or platform APIs. */
public final class CallSessionService {
    private record Pair(UUID first, UUID second) {
        static Pair of(UUID first, UUID second) { return first.compareTo(second) < 0 ? new Pair(first, second) : new Pair(second, first); }
    }
    public enum Code { OK, STALE_SESSION, UNAVAILABLE, FORBIDDEN, BUSY, THROTTLED, FULL, NOT_FOUND, INVALID_TARGET }
    public enum Role { MEMBER, MODERATOR, OWNER }
    public record Result(Code code, UUID conversationId) { }
    public record PlayerAccess(UUID playerId, UUID sessionId, boolean voiceReady, boolean canCall,
                               boolean canSend, boolean canReceive, boolean muted, boolean deafened) {
        public PlayerAccess { Objects.requireNonNull(playerId); Objects.requireNonNull(sessionId); }
    }
    public record ChannelPermissions(boolean canSend, boolean canReceive) {
        public boolean accessible() { return canSend || canReceive; }
    }
    public record ChannelAccess(String key, Map<UUID, ChannelPermissions> players) {
        public ChannelAccess {
            if (!VoiceConversation.sharedChannel(key)) throw new IllegalArgumentException("Unknown shared channel");
            players = Map.copyOf(players);
        }
    }
    public record GroupAccess(long groupId, boolean voiceEnabled, Map<UUID, Role> roles, dmmessenger.groups.GroupVoiceMode voiceMode) {
        public GroupAccess(long groupId, boolean voiceEnabled, Map<UUID, Role> roles) {
            this(groupId, voiceEnabled, roles, dmmessenger.groups.GroupVoiceMode.ISOLATED);
        }
        public GroupAccess {
            Objects.requireNonNull(voiceMode);
            if (groupId <= 0) throw new IllegalArgumentException("Invalid group ID");
            roles = Map.copyOf(roles);
            if (roles.values().stream().filter(role -> role == Role.OWNER).count() > 1)
                throw new IllegalArgumentException("A group can have only one owner");
        }
    }
    public record Invitation(UUID id, UUID callerId, UUID callerSession, UUID targetId, UUID targetSession,
                             long createdAtNanos, long expiresAtNanos) { }
    public record Limits(int maxConversations, int maxRoomParticipants, int maxCooldownEntries,
                         long invitationTimeoutNanos, long invitationCooldownNanos) {
        public static final Limits DEFAULTS = new Limits(256, 64, 4096, 30_000_000_000L, 3_000_000_000L);
        public Limits {
            if (maxConversations < 1 || maxRoomParticipants < 1 || maxRoomParticipants > VoiceConversation.MAX_PARTICIPANTS
                    || maxCooldownEntries < 1 || invitationTimeoutNanos <= 0 || invitationCooldownNanos <= 0
                    || invitationTimeoutNanos > Long.MAX_VALUE / 4 || invitationCooldownNanos > Long.MAX_VALUE / 4)
                throw new IllegalArgumentException("Invalid call limits");
        }
    }
    private static final class Active {
        final UUID id;
        final VoiceConversation.Kind kind;
        final long group;
        final String channelKey;
        final UUID caller, target;
        boolean independentJoins;
        final Map<UUID, UUID> participants = new LinkedHashMap<>();
        final Map<UUID, UUID> mutedBy = new HashMap<>();
        Active(UUID id, VoiceConversation.Kind kind, long group, UUID caller, UUID target) {
            this(id, kind, group, caller, target, "");
        }
        Active(UUID id, VoiceConversation.Kind kind, long group, UUID caller, UUID target, String channelKey) {
            this.id = id; this.kind = kind; this.group = group; this.caller = caller; this.target = target; this.channelKey = channelKey;
        }
    }
    private final LongSupplier clock;
    private final BiPredicate<UUID, UUID> allowPrivateCall;
    private final Limits limits;
    private Map<UUID, PlayerAccess> players = Map.of();
    private Map<Long, GroupAccess> groups = Map.of();
    private Map<String, ChannelAccess> channels = Map.of();
    private final Map<UUID, Invitation> invitations = new LinkedHashMap<>();
    private final Map<UUID, Active> active = new LinkedHashMap<>();
    private final Map<Long, UUID> rooms = new HashMap<>();
    private final Map<Pair, UUID> privateChannels = new HashMap<>();
    private final Map<String, UUID> sharedChannels = new HashMap<>();
    private final Map<UUID, UUID> occupied = new HashMap<>();
    private final Map<UUID, Long> lastInvited = new HashMap<>();

    /** Authorization must read authoritative cached rights and BOTH ignore directions; never do IO here. */
    public CallSessionService(LongSupplier clock, BiPredicate<UUID, UUID> allowPrivateCall, Limits limits) {
        this.clock = Objects.requireNonNull(clock); this.allowPrivateCall = Objects.requireNonNull(allowPrivateCall);
        this.limits = Objects.requireNonNull(limits);
    }
    public CallSessionService(LongSupplier clock, BiPredicate<UUID, UUID> allowPrivateCall) {
        this(clock, allowPrivateCall, Limits.DEFAULTS);
    }

    /** Publish the COMPLETE current game/member/role snapshot before exposing routing authority. */
    public synchronized void publish(Collection<PlayerAccess> playerFacts, Collection<GroupAccess> groupFacts) {
        publish(playerFacts, groupFacts, List.of());
    }
    public synchronized void publish(Collection<PlayerAccess> playerFacts, Collection<GroupAccess> groupFacts,
                                     Collection<ChannelAccess> channelFacts) {
        var nextPlayers = new HashMap<UUID, PlayerAccess>();
        for (var player : playerFacts) if (nextPlayers.put(player.playerId(), player) != null)
            throw new IllegalArgumentException("Duplicate player");
        var nextGroups = new HashMap<Long, GroupAccess>();
        for (var group : groupFacts) if (nextGroups.put(group.groupId(), group) != null)
            throw new IllegalArgumentException("Duplicate group");
        var nextChannels = new HashMap<String, ChannelAccess>();
        for (var channel : channelFacts) if (nextChannels.put(channel.key(), channel) != null)
            throw new IllegalArgumentException("Duplicate shared channel");
        players = Map.copyOf(nextPlayers); groups = Map.copyOf(nextGroups); channels = Map.copyOf(nextChannels);
        lastInvited.keySet().retainAll(players.keySet());
        reconcile();
    }

    public synchronized Result invite(UUID actor, UUID session, UUID target) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        if (actor.equals(target)) return result(Code.INVALID_TARGET);
        var recipient = players.get(target);
        if (!eligible(recipient)) return result(Code.UNAVAILABLE);
        if (occupied.containsKey(actor) || occupied.containsKey(target)) return result(Code.BUSY);
        long now = clock.getAsLong(); Long last = lastInvited.get(actor);
        if (last != null && now - last < limits.invitationCooldownNanos()) return result(Code.THROTTLED);
        if (last == null && lastInvited.size() >= limits.maxCooldownEntries()) return result(Code.FULL);
        lastInvited.put(actor, now);
        if (!allowed(actor, target)) return result(Code.FORBIDDEN);
        if (active.size() + invitations.size() >= limits.maxConversations()) return result(Code.FULL);
        UUID id = UUID.randomUUID();
        invitations.put(id, new Invitation(id, actor, session, target, recipient.sessionId(), now, now + limits.invitationTimeoutNanos()));
        occupied.put(actor, id); occupied.put(target, id);
        return new Result(Code.OK, id);
    }

    /** Each side independently joins this exact pair; an absent/busy peer is never reserved or admitted. */
    public synchronized Result joinPrivate(UUID actor, UUID session, UUID target) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        if (target == null || actor.equals(target)) return result(Code.INVALID_TARGET);
        Pair pair = Pair.of(actor, target);
        UUID channelId = privateChannels.get(pair); Active channel = channelId == null ? null : active.get(channelId);
        if (occupied.containsKey(actor)) {
            if (channel != null && session.equals(channel.participants.get(actor))) return new Result(Code.OK, channel.id);
            return result(Code.BUSY);
        }
        if (!allowed(actor, target)) return result(Code.FORBIDDEN);
        if (channel == null) {
            if (active.size() + invitations.size() >= limits.maxConversations()) return result(Code.FULL);
            channel = new Active(UUID.randomUUID(), VoiceConversation.Kind.PRIVATE, 0, actor, target);
            channel.independentJoins = true;
            active.put(channel.id, channel); privateChannels.put(pair, channel.id);
        }
        channel.participants.put(actor, session); occupied.put(actor, channel.id);
        return new Result(Code.OK, channel.id);
    }

    /** Intended peer metadata is separate from the joined participants used for routing. */
    public synchronized UUID privatePeer(UUID conversation, UUID viewer) {
        var channel = active.get(conversation);
        if (channel == null || channel.kind != VoiceConversation.Kind.PRIVATE) return null;
        if (channel.caller.equals(viewer)) return channel.target;
        return channel.target.equals(viewer) ? channel.caller : null;
    }

    public synchronized Result accept(UUID actor, UUID session, UUID conversation) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        Invitation invitation = invitations.get(conversation);
        if (invitation == null) return result(Code.NOT_FOUND);
        if (!invitation.targetId().equals(actor) || !invitation.targetSession().equals(session)) return result(Code.FORBIDDEN);
        if (!allowed(invitation.callerId(), actor)) { removeInvitation(invitation); return result(Code.FORBIDDEN); }
        var call = new Active(conversation, VoiceConversation.Kind.PRIVATE, 0, invitation.callerId(), actor);
        call.participants.put(invitation.callerId(), invitation.callerSession()); call.participants.put(actor, session);
        invitations.remove(conversation); active.put(conversation, call);
        return new Result(Code.OK, conversation);
    }

    public synchronized Result decline(UUID actor, UUID session, UUID conversation) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        var invitation = invitations.get(conversation);
        if (invitation == null) return result(Code.NOT_FOUND);
        if (!actor.equals(invitation.targetId()) || !session.equals(invitation.targetSession())) return result(Code.FORBIDDEN);
        removeInvitation(invitation); return new Result(Code.OK, conversation);
    }

    /** Either participant may cancel an invitation or end an active private conversation. */
    public synchronized Result end(UUID actor, UUID session, UUID conversation) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        var invitation = invitations.get(conversation);
        if (invitation != null) {
            if (!actor.equals(invitation.callerId()) && !actor.equals(invitation.targetId())) return result(Code.FORBIDDEN);
            removeInvitation(invitation); return new Result(Code.OK, conversation);
        }
        var call = active.get(conversation);
        if (call == null) return result(Code.NOT_FOUND);
        if (!session.equals(call.participants.get(actor))) return result(Code.FORBIDDEN);
        if (call.kind != VoiceConversation.Kind.PRIVATE) return result(Code.FORBIDDEN);
        if (call.independentJoins) removeParticipant(call, actor); else close(call);
        return new Result(Code.OK, conversation);
    }

    public synchronized Result joinGroup(UUID actor, UUID session, long groupId) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        var group = groups.get(groupId);
        if (group == null || !group.voiceEnabled() || !group.roles().containsKey(actor)) return result(Code.FORBIDDEN);
        if (occupied.containsKey(actor)) return result(Code.BUSY);
        UUID roomId = rooms.get(groupId); Active room = roomId == null ? null : active.get(roomId);
        if (room != null && room.participants.size() >= limits.maxRoomParticipants()) return result(Code.FULL);
        if (room == null) {
            if (active.size() + invitations.size() >= limits.maxConversations()) return result(Code.FULL);
            room = new Active(UUID.randomUUID(), VoiceConversation.Kind.GROUP, groupId, null, null);
            active.put(room.id, room); rooms.put(groupId, room.id);
        }
        room.participants.put(actor, session); occupied.put(actor, room.id);
        return new Result(Code.OK, room.id);
    }

    /** Only the two server-defined shared channels can be joined; rights never come from the request. */
    public synchronized Result joinChannel(UUID actor, UUID session, String key) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        if (!VoiceConversation.sharedChannel(key) || !channelPermissions(key, actor).accessible()) return result(Code.FORBIDDEN);
        UUID channelId = sharedChannels.get(key); Active channel = channelId == null ? null : active.get(channelId);
        if (occupied.containsKey(actor)) {
            if (channel != null && session.equals(channel.participants.get(actor))) return new Result(Code.OK, channel.id);
            return result(Code.BUSY);
        }
        if (channel != null && channel.participants.size() >= limits.maxRoomParticipants()) return result(Code.FULL);
        if (channel == null) {
            if (active.size() + invitations.size() >= limits.maxConversations()) return result(Code.FULL);
            channel = new Active(UUID.randomUUID(), VoiceConversation.Kind.CHANNEL, 0, null, null, key);
            active.put(channel.id, channel); sharedChannels.put(key, channel.id);
        }
        channel.participants.put(actor, session); occupied.put(actor, channel.id);
        return new Result(Code.OK, channel.id);
    }

    public synchronized Result leave(UUID actor, UUID session) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        UUID id = occupied.get(actor); if (id == null) return result(Code.NOT_FOUND);
        var invitation = invitations.get(id);
        if (invitation != null) removeInvitation(invitation);
        else {
            var call = active.get(id);
            if (call.kind == VoiceConversation.Kind.PRIVATE && !call.independentJoins) close(call); else removeParticipant(call, actor);
        }
        return new Result(Code.OK, id);
    }

    public synchronized Result kick(UUID actor, UUID session, long groupId, UUID target) {
        return moderate(actor, session, groupId, target, true, false);
    }
    public synchronized Result muteGroup(UUID actor, UUID session, long groupId, UUID target, boolean muted) {
        return moderate(actor, session, groupId, target, false, muted);
    }
    private Result moderate(UUID actor, UUID session, long groupId, UUID target, boolean kick, boolean muted) {
        reconcile();
        Code access = actorAccess(actor, session); if (access != Code.OK) return result(access);
        UUID id = rooms.get(groupId); Active room = id == null ? null : active.get(id);
        if (room == null) return result(Code.NOT_FOUND);
        if (!session.equals(room.participants.get(actor)) || !room.participants.containsKey(target)
                || !canModerate(groups.get(groupId), actor, target)) return result(Code.FORBIDDEN);
        if (kick) removeParticipant(room, target);
        else if (muted) room.mutedBy.put(target, actor); else room.mutedBy.remove(target);
        return new Result(Code.OK, id);
    }

    /** Stale disconnect callbacks cannot close the replacement player's conversations. */
    public synchronized void disconnect(UUID player, UUID session) {
        var access = players.get(player);
        if (access == null || !access.sessionId().equals(session)) return;
        var next = new HashMap<>(players); next.remove(player); players = Map.copyOf(next);
        lastInvited.remove(player); reconcile();
    }

    /** Active conversations only. The server adapter must filter UI visibility separately. */
    public synchronized Map<UUID, VoiceConversation> snapshot() {
        reconcile(); var result = new LinkedHashMap<UUID, VoiceConversation>();
        for (var call : active.values()) {
            var members = new LinkedHashMap<UUID, VoiceConversation.Participant>();
            for (var entry : call.participants.entrySet()) {
                var access = players.get(entry.getKey());
                var channel = call.kind == VoiceConversation.Kind.CHANNEL ? channelPermissions(call.channelKey, entry.getKey()) : null;
                members.put(entry.getKey(), new VoiceConversation.Participant(entry.getKey(), entry.getValue(),
                        access.canSend() && !access.muted() && !call.mutedBy.containsKey(entry.getKey()) && (channel == null || channel.canSend()),
                        access.canReceive() && !access.deafened() && (channel == null || channel.canReceive())));
            }
            result.put(call.id, new VoiceConversation(call.id, call.kind, call.group, members, call.channelKey,
                    call.kind == VoiceConversation.Kind.GROUP ? groups.get(call.group).voiceMode() : dmmessenger.groups.GroupVoiceMode.ISOLATED));
        }
        return Map.copyOf(result);
    }

    public synchronized List<UUID> groupJoinOrder(long groupId) {
        reconcile();
        UUID id = rooms.get(groupId); Active room = id == null ? null : active.get(id);
        return room == null ? List.of() : List.copyOf(room.participants.keySet());
    }
    public synchronized Map<UUID, Invitation> snapshotInvitations() { reconcile(); return Map.copyOf(invitations); }

    private void reconcile() {
        long now = clock.getAsLong();
        for (var invitation : List.copyOf(invitations.values())) {
            if (now - invitation.createdAtNanos() >= limits.invitationTimeoutNanos()
                    || !current(invitation.callerId(), invitation.callerSession())
                    || !current(invitation.targetId(), invitation.targetSession())
                    || !allowed(invitation.callerId(), invitation.targetId())) removeInvitation(invitation);
        }
        for (var call : List.copyOf(active.values())) {
            if (call.kind == VoiceConversation.Kind.PRIVATE) {
                if (!allowed(call.caller, call.target)) { close(call); continue; }
                if (call.independentJoins) {
                    for (var entry : List.copyOf(call.participants.entrySet()))
                        if (!current(entry.getKey(), entry.getValue())) removeParticipant(call, entry.getKey());
                } else if (!call.participants.entrySet().stream().allMatch(entry -> current(entry.getKey(), entry.getValue()))) close(call);
            } else if (call.kind == VoiceConversation.Kind.CHANNEL) {
                for (var entry : List.copyOf(call.participants.entrySet()))
                    if (!current(entry.getKey(), entry.getValue()) || !channelPermissions(call.channelKey, entry.getKey()).accessible())
                        removeParticipant(call, entry.getKey());
            } else {
                var group = groups.get(call.group);
                if (group == null || !group.voiceEnabled()) { close(call); continue; }
                for (var entry : List.copyOf(call.participants.entrySet()))
                    if (!current(entry.getKey(), entry.getValue()) || !group.roles().containsKey(entry.getKey())) removeParticipant(call, entry.getKey());
                call.mutedBy.entrySet().removeIf(entry -> !call.participants.containsKey(entry.getValue())
                        || !canModerate(group, entry.getValue(), entry.getKey()));
            }
        }
    }
    private Code actorAccess(UUID actor, UUID session) {
        var access = players.get(actor);
        if (access == null || !access.sessionId().equals(session)) return Code.STALE_SESSION;
        return eligible(access) ? Code.OK : Code.UNAVAILABLE;
    }
    private boolean current(UUID player, UUID session) { var access = players.get(player); return eligible(access) && access.sessionId().equals(session); }
    private ChannelPermissions channelPermissions(String key, UUID player) {
        var channel = channels.get(key);
        return channel == null ? new ChannelPermissions(false, false) : channel.players().getOrDefault(player, new ChannelPermissions(false, false));
    }
    private static boolean eligible(PlayerAccess player) { return player != null && player.voiceReady() && player.canCall(); }
    private boolean allowed(UUID caller, UUID target) {
        try { return allowPrivateCall.test(caller, target); } catch (RuntimeException unavailable) { return false; }
    }
    private static boolean canModerate(GroupAccess group, UUID actor, UUID target) {
        if (group == null || actor.equals(target)) return false;
        Role source = group.roles().get(actor), destination = group.roles().get(target);
        return source == Role.OWNER && destination != null && destination != Role.OWNER
                || source == Role.MODERATOR && destination == Role.MEMBER;
    }
    private void removeInvitation(Invitation invitation) {
        invitations.remove(invitation.id()); occupied.remove(invitation.callerId(), invitation.id()); occupied.remove(invitation.targetId(), invitation.id());
    }
    private void close(Active call) {
        active.remove(call.id); if (call.kind == VoiceConversation.Kind.GROUP) rooms.remove(call.group, call.id);
        else if (call.kind == VoiceConversation.Kind.CHANNEL) sharedChannels.remove(call.channelKey, call.id);
        else if (call.independentJoins) privateChannels.remove(Pair.of(call.caller, call.target), call.id);
        for (UUID id : call.participants.keySet()) occupied.remove(id, call.id);
    }
    private void removeParticipant(Active call, UUID player) {
        call.participants.remove(player); call.mutedBy.remove(player); occupied.remove(player, call.id);
        if (call.participants.isEmpty()) close(call);
    }
    private static Result result(Code code) { return new Result(code, null); }
}
