package dmmessenger.messenger;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Platform-independent data model and asynchronous persistence boundary. */
public interface MessengerRepository {
    public record SavedMessage(
            long id,
            UUID senderUuid,
            String senderName,
            UUID receiverUuid,
            String receiverName,
            String body,
            Long voiceId,
            int voiceDurationMs,
            long createdAt,
            Long readAt
    ) {
    }

    public record VoiceMeta(long id, String fileName, int durationMs, String channelType) {
    }

    public record ChannelMessage(
            long id,
            String channelType,
            String channelKey,
            String subType,
            UUID senderUuid,
            String senderName,
            String body,
            Long voiceId,
            int voiceDurationMs,
            long createdAt
    ) {
    }

    public record SavedChannelVoice(ChannelMessage message, List<UUID> viewers) {
        public SavedChannelVoice { viewers = List.copyOf(viewers); }
    }

    public record ChannelDialogSummary(
            String dialogId,
            String lastPreview,
            long lastMessageAt,
            int unreadCount,
            boolean hidden
    ) {
    }

    public record DialogSummary(
            UUID peerUuid,
            String peerName,
            String lastPreview,
            long lastMessageAt,
            int unreadCount
    ) {
    }

    public record KnownPlayer(UUID uuid, String name) {
    }


    CompletableFuture<SavedMessage> saveMessage(
            UUID senderUuid, String senderName,
            UUID receiverUuid, String receiverName,
            String body, Long voiceId, boolean markRead);
    CompletableFuture<SavedMessage> saveMessage(
            UUID senderUuid, String senderName,
            UUID receiverUuid, String receiverName,
            String body, Long voiceId, int voiceDurationMs, boolean markRead);
    CompletableFuture<List<DialogSummary>> loadDialogs(UUID viewerUuid, int limit);
    CompletableFuture<List<SavedMessage>> loadHistory(UUID viewerUuid, UUID peerUuid, long beforeId, int limit);
    CompletableFuture<Integer> markDialogRead(UUID readerUuid, UUID peerUuid);
    CompletableFuture<Integer> countTotalUnread(UUID receiverUuid);
    CompletableFuture<KnownPlayer> findKnownPlayer(String name);
    CompletableFuture<KnownPlayer> findKnownPlayer(UUID uuid);
    CompletableFuture<Void> rememberPlayer(UUID uuid, String name);
    CompletableFuture<List<KnownPlayer>> searchKnownPlayers(String query, UUID excludeUuid, int limit);
    CompletableFuture<Void> setPmEnabled(UUID playerUuid, String name, boolean enabled);
    CompletableFuture<Map<UUID, Boolean>> loadPmSettings();
    CompletableFuture<Long> saveVoiceNote(UUID ownerUuid, String fileName, int durationMs, int sizeBytes);
    CompletableFuture<VoiceMeta> getAuthorizedVoiceNote(long voiceId, UUID requesterUuid);
    CompletableFuture<ChannelMessage> saveChannelMessage(
            String channelType, String channelKey, String subType,
            UUID senderUuid, String senderName, String body, List<UUID> viewers);
    CompletableFuture<ChannelMessage> saveChannelMessage(
            String channelType, String channelKey, String subType,
            UUID senderUuid, String senderName, String body, Long voiceId, int voiceDurationMs,
            List<UUID> viewers);
    CompletableFuture<SavedChannelVoice> saveChannelVoice(
            String channelType, String channelKey, String subType, UUID senderUuid, String senderName,
            long voiceId, int voiceDurationMs, List<UUID> viewers);
    default CompletableFuture<List<ChannelMessage>> loadChannelHistory(
            UUID viewerUuid, String dialogId, long beforeId, int limit) {
        return loadChannelHistory(viewerUuid, dialogId, beforeId, limit, null);
    }
    CompletableFuture<List<ChannelMessage>> loadChannelHistory(
            UUID viewerUuid, String dialogId, long beforeId, int limit, Set<String> allowedSubTypes);
    default CompletableFuture<ChannelDialogSummary> loadChannelDialogSummary(UUID viewerUuid, String dialogId) {
        return loadChannelDialogSummary(viewerUuid, dialogId, null);
    }
    CompletableFuture<ChannelDialogSummary> loadChannelDialogSummary(
            UUID viewerUuid, String dialogId, Set<String> allowedSubTypes);
    default CompletableFuture<Void> markChannelRead(UUID viewerUuid, String dialogId) {
        return markChannelRead(viewerUuid, dialogId, null);
    }
    CompletableFuture<Void> markChannelRead(UUID viewerUuid, String dialogId, Set<String> allowedSubTypes);
    default CompletableFuture<Void> hideMessageForMe(UUID viewerUuid, String dialogId, long messageId) {
        return hideMessageForMe(viewerUuid, dialogId, messageId, null);
    }
    CompletableFuture<Void> hideMessageForMe(UUID viewerUuid, String dialogId, long messageId, Set<String> allowedSubTypes);
    CompletableFuture<UUID> deletePrivateMessageForAll(UUID actorUuid, long messageId);
    default CompletableFuture<Void> clearOrDeleteDialog(UUID viewerUuid, String dialogId, boolean hide) {
        return clearOrDeleteDialog(viewerUuid, dialogId, hide, null);
    }
    CompletableFuture<Void> clearOrDeleteDialog(UUID viewerUuid, String dialogId, boolean hide, Set<String> allowedSubTypes);
}
