package dmmessenger.moderation;

import java.util.concurrent.CompletableFuture;

/** Shared moderation and reports persistence boundary; no platform or SQL types. */
public interface ModerationRepository extends AutoCloseable {
    public record ReportSummary(
            long id, String authorUuid, String authorName, String body, String status,
            long createdAt, String dimensionId, double x, double y, double z) { }
    public record ActiveMute(
            java.util.UUID targetUuid,
            String targetName,
            String actorName,
            String reason,
            long issuedAt,
            Long expiresAt) {
        public boolean isExpired(long nowMillis) {
            return expiresAt != null && nowMillis >= expiresAt;
        }
    }

    CompletableFuture<Long> createReport(
            java.util.UUID authorUuid, String authorName, String body,
            String dimensionId, double x, double y, double z);
    CompletableFuture<java.util.List<ReportSummary>> listReports(java.util.UUID authorFilterOrNull, int limit);
    /** Finds any report by its stable ID, including reports outside the latest list page. */
    CompletableFuture<ReportSummary> getReport(long reportId);
    CompletableFuture<Boolean> updateReportStatus(
            long reportId, java.util.UUID actorUuid, String actorName, String toStatus);
    CompletableFuture<Boolean> toggleIgnore(java.util.UUID ownerUuid, java.util.UUID ignoredUuid);
    CompletableFuture<Boolean> isIgnored(java.util.UUID ownerUuid, java.util.UUID targetUuid);
    CompletableFuture<ActiveMute> createMute(
            java.util.UUID targetUuid, String targetName,
            java.util.UUID actorUuid, String actorName, String reason, Long durationMillis);
    CompletableFuture<Integer> revokeMutes(java.util.UUID targetUuid, java.util.UUID actorUuid);
    CompletableFuture<java.util.Map<java.util.UUID, ActiveMute>> loadActiveMutes();
    CompletableFuture<Void> setCustomNickname(
            java.util.UUID playerUuid, String lastKnownName, String nicknameOrNull);
    CompletableFuture<java.util.Map<java.util.UUID, String>> loadCustomNicknames();
    @Override void close();
}
