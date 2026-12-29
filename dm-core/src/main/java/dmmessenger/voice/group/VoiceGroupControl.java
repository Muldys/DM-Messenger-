package dmmessenger.voice.group;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Authenticated transport requests and per-viewer projections of persistent DM groups. */
public final class VoiceGroupControl {
    private VoiceGroupControl() { }
    public enum Action { LIST, DETAILS, CREATE, JOIN, LEAVE, RENAME, SET_PASSWORD, DELETE, KICK, TRANSFER, UPDATE_SETTINGS, SET_MODE }

    public record Request(UUID playerId, UUID sessionId, Action action, UUID groupId,
                          String name, String password, UUID targetPlayer, String requestId, int groupMode) {
        public Request(UUID playerId, UUID sessionId, Action action, UUID groupId,
                       String name, String password, UUID targetPlayer) {
            this(playerId, sessionId, action, groupId, name, password, targetPlayer, "");
        }
        public Request(UUID playerId, UUID sessionId, Action action, UUID groupId,
                       String name, String password, UUID targetPlayer, String requestId) {
            this(playerId, sessionId, action, groupId, name, password, targetPlayer, requestId, -1);
        }
        public Request {
            if (groupMode < -1 || groupMode > 2) throw new IllegalArgumentException("Invalid group mode");
            Objects.requireNonNull(playerId); Objects.requireNonNull(sessionId); Objects.requireNonNull(action);
            if (action != Action.UPDATE_SETTINGS) {
                name = Objects.requireNonNullElse(name, "");
                password = Objects.requireNonNullElse(password, "");
            }
            requestId = Objects.requireNonNullElse(requestId, "");
            if (name != null && name.length() > 512 || password != null && password.length() > 512 || requestId.length() > 128)
                throw new IllegalArgumentException("Group input too long");
        }
        /** Credentials must never enter diagnostic logs. */
        @Override public String toString() { return "VoiceGroupRequest[" + action + ", player=" + playerId + ", group=" + groupId + "]"; }
    }
    public record Member(UUID playerId, String name, boolean moderator, boolean muted, boolean deafened) {
        public Member { Objects.requireNonNull(playerId); Objects.requireNonNull(name); }
    }
    public record Group(UUID id, String name, boolean passwordProtected, UUID ownerId,
                        String ownerName, List<Member> members, dmmessenger.groups.GroupVoiceMode voiceMode) {
        public Group(UUID id, String name, boolean passwordProtected, UUID ownerId, String ownerName, List<Member> members) {
            this(id, name, passwordProtected, ownerId, ownerName, members, dmmessenger.groups.GroupVoiceMode.ISOLATED);
        }
        public Group {
            Objects.requireNonNull(id); Objects.requireNonNull(name); Objects.requireNonNull(ownerId);
            Objects.requireNonNull(ownerName); members = List.copyOf(members);
            Objects.requireNonNull(voiceMode);
        }
    }
    public record Snapshot(List<Group> groups, UUID joinedGroup, UUID audioScopeId, String message, String requestId) {
        public Snapshot(List<Group> groups, UUID joinedGroup, UUID audioScopeId, String message) {
            this(groups, joinedGroup, audioScopeId, message, "");
        }
        public Snapshot {
            groups = List.copyOf(groups); message = Objects.requireNonNullElse(message, "");
            requestId = Objects.requireNonNullElse(requestId, "");
            if (requestId.length() > 128) throw new IllegalArgumentException("Group request ID too long");
            if ((joinedGroup == null) != (audioScopeId == null)) throw new IllegalArgumentException("Incomplete voice group scope");
            if (groups.size() > 512) throw new IllegalArgumentException("Too many groups");
        }
    }
}
