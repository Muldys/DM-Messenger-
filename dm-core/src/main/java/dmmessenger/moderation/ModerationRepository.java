package dmmessenger.moderation;

import java.util.concurrent.CompletableFuture;

/** Shared moderation and reports persistence boundary; no platform or SQL types. */
public interface ModerationRepository extends AutoCloseable {
    public record ReportSummary(
            long id, String authorUuid, String authorName, String body, String status,
            long createdAt, String dimensionId, double x, double y, double z,
            String targetUuid, String targetName,
            String assignedModeratorUuid, String assignedModeratorName,
            String resolvedModeratorUuid, String resolvedModeratorName) {
        public ReportSummary(
                long id, String authorUuid, String authorName, String body, String status,
                long createdAt, String dimensionId, double x, double y, double z) {
            this(id, authorUuid, authorName, body, status, createdAt, dimensionId, x, y, z,
                    null, null, null, null, null, null);
        }
    }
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

    default CompletableFuture<Long> createReport(
            java.util.UUID authorUuid, String authorName, String body,
            String dimensionId, double x, double y, double z) {
        return createReport(authorUuid, authorName, body, dimensionId, x, y, z, null, null);
    }
    /** Creates a report with a player identity, or a server report when both target values are null. */
    CompletableFuture<Long> createReport(
            java.util.UUID authorUuid, String authorName, String body,
            String dimensionId, double x, double y, double z, java.util.UUID targetUuid, String targetName);
    CompletableFuture<java.util.List<ReportSummary>> listReports(java.util.UUID authorFilterOrNull, int limit);
    /** Finds any report by its stable ID, including reports outside the latest list page. */
    CompletableFuture<ReportSummary> getReport(long reportId);
    default CompletableFuture<Boolean> updateReportStatus(
            long reportId, java.util.UUID actorUuid, String actorName, String toStatus) {
        return updateReportStatus(reportId, actorUuid, actorName, toStatus, null);
    }
    /** Returns false if the report is missing or its current status differs from the expected status. */
    CompletableFuture<Boolean> updateReportStatus(
            long reportId, java.util.UUID actorUuid, String actorName, String toStatus, String expectedStatus);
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
