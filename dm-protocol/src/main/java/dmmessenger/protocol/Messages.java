package dmmessenger.protocol;

import java.util.List;

public final class Messages {
    private Messages() { }

    public record Hello(int protocol, int capabilities) { }

    public record Welcome(int protocol, int capabilities) { }

    public record GroupAction(String action, long groupId, String arg1, String arg2) { }

    public record GroupDetails(long groupId, String name, String ownerUuid, String ownerName,
                               boolean hasPassword, boolean voiceEnabled, int chatColor, List<MemberEntry> members, int groupMode) {
        public GroupDetails(long groupId, String name, String ownerUuid, String ownerName, boolean hasPassword,
                            boolean voiceEnabled, int chatColor, List<MemberEntry> members) {
            this(groupId, name, ownerUuid, ownerName, hasPassword, voiceEnabled, chatColor, members, 2);
        }
        public GroupDetails { if (groupMode < 0 || groupMode > 2) throw new IllegalArgumentException("Invalid group voice mode"); }
    }

    public record MemberEntry(String uuid, String name, boolean moderator) { }

    public record GroupsSnapshot(int maxGroups, List<GroupEntry> myGroups, List<GroupEntry> searchResults,
                                 String statusMessage, boolean isError, boolean canAdminDelete) { }

    public record GroupEntry(long id, String name, String ownerUuid, String ownerName, boolean hasPassword,
                             int memberCount, boolean isMember, int chatColor) { }

    public record MessengerAction(String action, String targetUuid, long beforeId, String text) { }

    public record MessengerDialogs(List<DialogEntry> dialogs, List<PlayerSearchEntry> searchResults) { }

    public record DialogEntry(String peerUuid, String peerName, String peerPrefix, boolean online, String lastPreview,
                              long lastMessageAt, int unreadCount) { }

    public record PlayerSearchEntry(String uuid, String name, String prefix, boolean online) { }

    public record MessengerEvent(String peerUuid, String peerName, String peerPrefix, boolean online,
                                 MessageEntry message) { }

    public record MessengerHistory(String peerUuid, String peerName, String peerPrefix, boolean online, boolean hasMore,
                                   List<MessageEntry> messages) { }

    public record MessageEntry(long id, boolean outgoing, String body, long voiceId, int voiceDurationMs, long createdAt,
                               boolean read) { }

    public record OpenGroupsGui(int nonce) { }

    public record OpenMessenger(String initialPeerUuid, String initialPeerName) { }

    public record TabChatSend(String tabId, String message) { }

    /** The platform supplies the formatted text representation and its codec. */
    public record TabMessage<T>(String tabId, T message) { }

    public record TabsSync(List<TabEntry> tabs) { }

    public record TabEntry(String id, String displayName, String defaultChannel, boolean unreadCounter, int chatColor) { }

    public record VoiceAvailability(boolean local, boolean global, boolean admin, boolean groups) { }

    public record VoiceData(long voiceId, int durationMs, byte[] audioData) { }

    public record VoiceRequest(long voiceId) { }

    public record VoiceSend(String targetUuid, int durationMs, byte[] audioData) { }
}
