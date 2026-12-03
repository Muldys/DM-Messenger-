package dmmessenger.groups;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Platform-independent data model and asynchronous persistence boundary. */
public interface GroupRepository extends AutoCloseable {
    public record GroupInfo(
            long id,
            String name,
            UUID ownerUuid,
            String ownerName,
            boolean hasPassword,
            int memberCount,
            boolean isMember,
            int chatColor
    ) {
    }

    public record GroupMember(UUID playerUuid, String playerName, long joinedAt, boolean moderator) {
    }

    public record GroupDetails(
            long id,
            String name,
            UUID ownerUuid,
            String ownerName,
            boolean hasPassword,
            boolean voiceEnabled,
            int chatColor,
            List<GroupMember> members
    ) {
        public GroupDetails { members = List.copyOf(members); }

        public boolean canManage(UUID player) {
            return GroupRoles.canManage(this, player);
        }
    }

    public record ActionResult(
            boolean ok,
            String message,
            GroupDetails details,
            List<UUID> affectedPlayers
    ) {
        public ActionResult { affectedPlayers = List.copyOf(affectedPlayers); }

        public static ActionResult fail(String message) {
            return new ActionResult(false, message, null, List.of());
        }

        public static ActionResult success(String message, GroupDetails details, List<UUID> affectedPlayers) {
            return new ActionResult(true, message, details, affectedPlayers);
        }
    }


    CompletableFuture<List<GroupInfo>> listPlayerGroups(UUID playerUuid);
    CompletableFuture<List<GroupInfo>> searchGroups(UUID viewerUuid, String query, int limit);
    CompletableFuture<GroupDetails> getGroupDetails(long groupId);
    CompletableFuture<List<UUID>> getGroupMemberUuids(long groupId);
    CompletableFuture<ActionResult> createGroup(
            UUID ownerUuid, String ownerName, String rawName, String rawPassword);
    CompletableFuture<ActionResult> joinGroup(
            long groupId, UUID playerUuid, String playerName, String rawPassword);
    CompletableFuture<ActionResult> adminJoinGroup(long groupId, UUID playerUuid, String playerName);
    CompletableFuture<ActionResult> leaveGroup(long groupId, UUID playerUuid);
    CompletableFuture<ActionResult> renameGroup(long groupId, UUID actorUuid, String rawNewName);
    CompletableFuture<ActionResult> setChatColor(long groupId, UUID actorUuid, String rawColor);
    CompletableFuture<ActionResult> setPassword(long groupId, UUID actorUuid, String rawNewPassword);
    CompletableFuture<ActionResult> setVoiceEnabled(long groupId, UUID actorUuid, boolean enabled);
    CompletableFuture<ActionResult> setModerator(long groupId, UUID actorUuid, UUID targetUuid, boolean moderator);
    CompletableFuture<ActionResult> kickMember(long groupId, UUID actorUuid, UUID targetUuid);
    CompletableFuture<ActionResult> transferOwnership(long groupId, UUID actorUuid, UUID newOwnerUuid);
    CompletableFuture<ActionResult> deleteGroup(long groupId, UUID actorUuid);
    CompletableFuture<ActionResult> adminDeleteGroup(long groupId);
    @Override void close();
}
