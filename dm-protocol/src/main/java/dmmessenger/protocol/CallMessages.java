package dmmessenger.protocol;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Optional call-control models; the authenticated connection supplies the actor identity. */
public final class CallMessages {
    public static final int MAX_PARTICIPANTS = 64;
    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_REASON_CHARS = 256;
    public static final int MAX_CHANNEL_KEY_CHARS = 7;
    private CallMessages() { }

    public enum Action { INVITE, ACCEPT, DECLINE, END, JOIN_ROOM, LEAVE_ROOM, KICK, SET_MUTE, SET_DEAFEN, SET_CALLS_ALLOWED, JOIN_PRIVATE, JOIN_CHANNEL, LEAVE_CHANNEL }
    public enum State { IDLE, OUTGOING, INCOMING, ACTIVE, ROOM, ENDED, CHANNEL }
    public enum Role { MEMBER, MODERATOR, OWNER }

    public record CallAction(Action action, UUID conversationId, UUID targetPlayer, long groupId, boolean value, String channelKey) {
        public CallAction(Action action, UUID conversationId, UUID targetPlayer, long groupId, boolean value) {
            this(action, conversationId, targetPlayer, groupId, value, "");
        }
        public CallAction {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(channelKey, "channelKey");
            require(action == Action.JOIN_CHANNEL ? sharedChannel(channelKey) : channelKey.isEmpty(), "channel key");
            if (groupId < 0) throw new IllegalArgumentException("groupId must be nonnegative");
            if (action != Action.SET_MUTE && action != Action.SET_DEAFEN && action != Action.SET_CALLS_ALLOWED && value)
                throw new IllegalArgumentException("Only explicit state actions have a value");
            switch (action) {
                case INVITE, JOIN_PRIVATE -> require(conversationId == null && targetPlayer != null && groupId == 0, "private target");
                case JOIN_ROOM -> require(conversationId == null && targetPlayer == null && groupId > 0, "room group");
                case JOIN_CHANNEL -> require(conversationId == null && targetPlayer == null && groupId == 0, "shared channel");
                case ACCEPT, DECLINE, END, LEAVE_ROOM, LEAVE_CHANNEL -> require(conversationId != null && targetPlayer == null && groupId == 0, "conversation");
                case KICK, SET_MUTE, SET_DEAFEN -> require(conversationId != null && targetPlayer != null && groupId == 0, "participant state");
                case SET_CALLS_ALLOWED -> require(conversationId == null && targetPlayer == null && groupId == 0, "call preference");
            }
        }
    }

    public record Participant(UUID playerId, UUID sessionId, String name, Role role, boolean muted, boolean deafened) {
        public Participant {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(role, "role");
            require(name != null && !name.isBlank() && name.length() <= MAX_NAME_CHARS
                    && name.codePoints().noneMatch(Character::isISOControl), "participant name");
        }
    }

    public record CallSnapshot(State state, UUID conversationId, long groupId, List<Participant> participants,
                               String reason, boolean callsAllowed, UUID audioScopeId, UUID privatePeerId, String channelKey, int groupMode) {
        public CallSnapshot(State state, UUID conversationId, long groupId, List<Participant> participants,
                            String reason, boolean callsAllowed, UUID audioScopeId, UUID privatePeerId, String channelKey) {
            this(state, conversationId, groupId, participants, reason, callsAllowed, audioScopeId, privatePeerId, channelKey, 2);
        }
        public CallSnapshot(State state, UUID conversationId, long groupId, List<Participant> participants, String reason) {
            this(state, conversationId, groupId, participants, reason, true);
        }
        public CallSnapshot(State state, UUID conversationId, long groupId, List<Participant> participants, String reason, boolean callsAllowed) {
            this(state, conversationId, groupId, participants, reason, callsAllowed,
                    state == State.ACTIVE || state == State.ROOM || state == State.CHANNEL ? conversationId : null);
        }
        /** Compatibility for old two-person snapshots; current adapters supply the viewer's peer explicitly. */
        public CallSnapshot(State state, UUID conversationId, long groupId, List<Participant> participants,
                            String reason, boolean callsAllowed, UUID audioScopeId) {
            this(state, conversationId, groupId, participants, reason, callsAllowed, audioScopeId,
                    state == State.ACTIVE && participants != null && participants.size() == 2 ? participants.get(participants.size() - 1).playerId() : null);
        }
        public CallSnapshot(State state, UUID conversationId, long groupId, List<Participant> participants,
                            String reason, boolean callsAllowed, UUID audioScopeId, UUID privatePeerId) {
            this(state, conversationId, groupId, participants, reason, callsAllowed, audioScopeId, privatePeerId, "");
        }
        public CallSnapshot {
            require(groupMode >= 0 && groupMode <= 2, "group mode");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(participants, "participants");
            Objects.requireNonNull(channelKey, "channelKey");
            require(state == State.CHANNEL ? sharedChannel(channelKey)
                    : state == State.ENDED ? channelKey.isEmpty() || sharedChannel(channelKey) : channelKey.isEmpty(), "channel key");
            require(participants.size() <= MAX_PARTICIPANTS, "participant count");
            participants = List.copyOf(participants);
            require(reason != null && reason.length() <= MAX_REASON_CHARS, "reason");
            require(groupId >= 0, "groupId");
            require(state == State.ACTIVE || state == State.ROOM || state == State.CHANNEL ? audioScopeId != null : audioScopeId == null, "audio scope");
            var ids = new HashSet<UUID>();
            for (var participant : participants) require(ids.add(participant.playerId()), "duplicate participant");
            switch (state) {
                case IDLE -> require(conversationId == null && groupId == 0 && participants.isEmpty() && privatePeerId == null, "idle snapshot");
                case OUTGOING, INCOMING -> require(conversationId != null && groupId == 0 && participants.size() == 2, "private invitation snapshot");
                case ACTIVE -> {
                    require(conversationId != null && groupId == 0 && !participants.isEmpty() && participants.size() <= 2
                            && privatePeerId != null, "private channel snapshot");
                    require(participants.size() == 2 ? ids.contains(privatePeerId) : !ids.contains(privatePeerId), "private peer");
                }
                case ROOM -> require(conversationId != null && groupId > 0 && !participants.isEmpty() && privatePeerId == null, "room snapshot");
                case CHANNEL -> require(conversationId != null && groupId == 0 && !participants.isEmpty() && privatePeerId == null, "shared channel snapshot");
                case ENDED -> require(conversationId != null && participants.isEmpty(), "ended snapshot");
            }
            require(groupId == 0 || privatePeerId == null, "group private peer");
            require(channelKey.isEmpty() || groupId == 0 && privatePeerId == null, "shared channel metadata");
        }
    }

    private static void require(boolean valid, String field) {
        if (!valid) throw new IllegalArgumentException("Invalid " + field);
    }
    private static boolean sharedChannel(String key) { return "general".equals(key) || "admin".equals(key); }
}
