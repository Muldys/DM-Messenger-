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
            int chatColor,
            GroupVoiceMode voiceMode
    ) {
        public GroupInfo(long id, String name, UUID ownerUuid, String ownerName, boolean hasPassword,
                         int memberCount, boolean isMember, int chatColor) {
            this(id, name, ownerUuid, ownerName, hasPassword, memberCount, isMember, chatColor, GroupVoiceMode.ISOLATED);
        }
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
            List<GroupMember> members,
            GroupVoiceMode voiceMode
    ) {
        public GroupDetails(long id, String name, UUID ownerUuid, String ownerName, boolean hasPassword,
                            boolean voiceEnabled, int chatColor, List<GroupMember> members) {
            this(id, name, ownerUuid, ownerName, hasPassword, voiceEnabled, chatColor, members, GroupVoiceMode.ISOLATED);
        }
        public GroupDetails { members = List.copyOf(members); java.util.Objects.requireNonNull(voiceMode); }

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
    /** Null leaves a setting unchanged; an empty password removes password protection. */
    default CompletableFuture<ActionResult> updateSettings(long groupId, UUID actorUuid, String rawName, String rawPassword) {
        return CompletableFuture.completedFuture(ActionResult.fail("Обновление настроек группы недоступно."));
    }
    CompletableFuture<ActionResult> setVoiceEnabled(long groupId, UUID actorUuid, boolean enabled);
    default CompletableFuture<ActionResult> setVoiceMode(long groupId, UUID actorUuid, GroupVoiceMode mode) {
        return CompletableFuture.completedFuture(ActionResult.fail("Режим голоса недоступен."));
    }
    /** Internal authority: CAS owner and the current voice-room order are supplied by the coordinator. */
    default CompletableFuture<ActionResult> finishVoiceParticipation(long groupId, UUID expectedOwner, UUID replacementOwner) {
        return CompletableFuture.completedFuture(ActionResult.fail("Изменение голосовой группы недоступно."));
    }
    CompletableFuture<ActionResult> setModerator(long groupId, UUID actorUuid, UUID targetUuid, boolean moderator);
    CompletableFuture<ActionResult> kickMember(long groupId, UUID actorUuid, UUID targetUuid);
    CompletableFuture<ActionResult> transferOwnership(long groupId, UUID actorUuid, UUID newOwnerUuid);
    CompletableFuture<ActionResult> deleteGroup(long groupId, UUID actorUuid);
    CompletableFuture<ActionResult> adminDeleteGroup(long groupId);
    @Override void close();
}
