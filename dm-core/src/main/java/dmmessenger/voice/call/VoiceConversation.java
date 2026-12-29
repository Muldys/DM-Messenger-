package dmmessenger.voice.call;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Server-side routing authority, not a client-discoverable room directory. */
public record VoiceConversation(UUID id, Kind kind, long groupId, Map<UUID, Participant> participants, String channelKey,
                                dmmessenger.groups.GroupVoiceMode voiceMode) {
    public static final int MAX_PARTICIPANTS = 64;
    public enum Kind { PRIVATE, GROUP, CHANNEL }
    public VoiceConversation(UUID id, Kind kind, long groupId, Map<UUID, Participant> participants) {
        this(id, kind, groupId, participants, "");
    }
    public VoiceConversation(UUID id, Kind kind, long groupId, Map<UUID, Participant> participants, String channelKey) {
        this(id, kind, groupId, participants, channelKey, dmmessenger.groups.GroupVoiceMode.ISOLATED);
    }
    public static boolean sharedChannel(String key) { return "general".equals(key) || "admin".equals(key); }
    public record Participant(UUID playerId, UUID sessionId, boolean canSend, boolean canReceive) {
        public Participant {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(sessionId, "sessionId");
        }
    }
    public VoiceConversation {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(voiceMode, "voiceMode");
        Objects.requireNonNull(channelKey, "channelKey");
        if (kind == Kind.CHANNEL ? !sharedChannel(channelKey) : !channelKey.isEmpty())
            throw new IllegalArgumentException("Invalid shared channel key");
        participants = Map.copyOf(participants);
        if (participants.isEmpty() || participants.size() > MAX_PARTICIPANTS)
            throw new IllegalArgumentException("Conversation size must be 1..64");
        if (kind == Kind.PRIVATE && (groupId != 0 || participants.size() > 2))
            throw new IllegalArgumentException("Private conversation requires one or two participants and no group");
        if (kind == Kind.GROUP && groupId <= 0) throw new IllegalArgumentException("Invalid group ID");
        if (kind == Kind.CHANNEL && groupId != 0) throw new IllegalArgumentException("Shared channel cannot have a group");
        for (var entry : participants.entrySet()) if (!entry.getKey().equals(entry.getValue().playerId()))
            throw new IllegalArgumentException("Participant map key differs from player ID");
    }
}
