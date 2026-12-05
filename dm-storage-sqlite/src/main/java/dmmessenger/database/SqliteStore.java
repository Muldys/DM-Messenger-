package dmmessenger.database;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class SqliteStore implements dmmessenger.moderation.ModerationRepository {
    private static final String[] MIGRATIONS = {
            "/db/migrations/V001__initial.sql",
            "/db/migrations/V002__groups.sql",
            "/db/migrations/V003__custom_nickname.sql",
            "/db/migrations/V004__messenger.sql",
            "/db/migrations/V005__messenger_extended.sql",
            "/db/migrations/V006__channel_voice.sql",
            "/db/migrations/V007__group_appearance.sql",
            "/db/migrations/V008__group_moderators.sql",
            "/db/migrations/V009__report_participants.sql",
            "/db/migrations/V010__channel_audience.sql"
    };
    private static final String REPORT_COLUMNS =
            "id, author_uuid, author_name, body, status, created_at, dimension_id, x, y, z, "
                    + "target_uuid, target_name, assigned_moderator_uuid, assigned_moderator_name, "
                    + "resolved_moderator_uuid, resolved_moderator_name";
    private final ThreadPoolExecutor executor;
    private final Path file;
    private final int busyTimeout;
    private final ConnectionFactory connectionFactory;
    private Connection connection;
    private volatile String engineVersion = "not opened";
    private boolean closing;

    @FunctionalInterface
    public interface ConnectionFactory { Connection open(Path file) throws Exception; }

    public SqliteStore(Path file, int busyTimeout, int queueCapacity) {
        this(file, busyTimeout, queueCapacity, path -> {
            Class.forName("org.sqlite.JDBC");
            return DriverManager.getConnection("jdbc:sqlite:" + path);
        });
    }

    /** Allows an adapter to isolate its JDBC driver from other server plugins. */
    public SqliteStore(Path file, int busyTimeout, int queueCapacity, ConnectionFactory connectionFactory) {
        this.file = file.toAbsolutePath().normalize();
        this.busyTimeout = busyTimeout;
        this.connectionFactory = java.util.Objects.requireNonNull(connectionFactory);
        this.executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), task -> {
                    Thread thread = new Thread(task, "dmmessenger-sqlite");
                    thread.setDaemon(false);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        executor.prestartCoreThread();
    }

    public CompletableFuture<Void> initialize() {
        return execute(c -> {
            if (connection != null) throw new IllegalStateException("БД уже открыта");
            Files.createDirectories(file.getParent());
            connection = connectionFactory.open(file);
            try (var statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("PRAGMA busy_timeout=" + busyTimeout);
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=FULL");
                try (ResultSet result = statement.executeQuery("SELECT sqlite_version()")) {
                    if (!result.next()) throw new SQLException("Нет версии SQLite");
                    engineVersion = result.getString(1);
                }
            }
            if (compareVersion(engineVersion, "3.27.0") < 0)
                throw new SQLException("SQLite слишком старый для выбранного режима WAL и VACUUM INTO: " + engineVersion);
            migrate();
            return null;
        }, false);
    }

    public <T> CompletableFuture<T> submit(SqlWork<T> work) { return execute(work, true); }

    private synchronized <T> CompletableFuture<T> execute(SqlWork<T> work, boolean requireConnection) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closing) return CompletableFuture.failedFuture(new IllegalStateException("SQLite закрывается"));
        try {
            executor.execute(() -> {
                try {
                    if (requireConnection && connection == null) throw new IllegalStateException("SQLite ещё не открыт");
                    future.complete(work.run(connection));
                } catch (Throwable error) {
                    future.completeExceptionally(error);
                }
            });
        } catch (RejectedExecutionException error) { future.completeExceptionally(error); }
        return future;
    }

    private void migrate() throws Exception {
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL, checksum TEXT NOT NULL)");
            try (ResultSet result = statement.executeQuery("SELECT COALESCE(MAX(version),0) FROM schema_migrations")) {
                if (!result.next()) throw new SQLException("Не удалось проверить версию схемы");
                if (result.getInt(1) > MIGRATIONS.length) throw new SQLException("БД создана более новой версией DM Messenger");
            }
        }
        for (int i = 0; i < MIGRATIONS.length; i++) {
            int version = i + 1;
            String label = String.format(Locale.ROOT, "V%03d", version);
            String resource = MIGRATIONS[i];
            String sql;
            try (InputStream in = SqliteStore.class.getResourceAsStream(resource)) {
                if (in == null) throw new SQLException("Отсутствует SQL-миграция " + label);
                sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));
            boolean alreadyApplied = false;
            try (var query = connection.prepareStatement("SELECT checksum FROM schema_migrations WHERE version=?")) {
                query.setInt(1, version);
                try (ResultSet result = query.executeQuery()) {
                    if (result.next()) {
                        if (!checksum.equals(result.getString(1))) {
                            throw new SQLException("Изменён checksum применённой миграции " + label);
                        }
                        alreadyApplied = true;
                    }
                }
            }
            if (alreadyApplied) continue;

            // SQLite online backup includes committed pages still present in the WAL.
            Path backup = file.resolveSibling(file.getFileName() + ".before-" + label.toLowerCase(Locale.ROOT)
                    + "-" + Instant.now().toEpochMilli() + ".bak");
            try (var statement = connection.createStatement()) {
                statement.execute("VACUUM INTO '" + backup.toString().replace("'", "''") + "'");
            }
            connection.setAutoCommit(false);
            try {
                try (var statement = connection.createStatement()) {
                    for (String part : sql.split(";")) if (!part.isBlank()) statement.execute(part);
                }
                try (var insert = connection.prepareStatement("INSERT INTO schema_migrations VALUES(?,?,?)")) {
                    insert.setInt(1, version);
                    insert.setLong(2, Instant.now().toEpochMilli());
                    insert.setString(3, checksum);
                    insert.executeUpdate();
                }
                connection.commit();
            } catch (Exception error) {
                try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
                throw error;
            } finally { connection.setAutoCommit(true); }
        }
    }

    public String engineVersion() { return engineVersion; }



    @Override
    public CompletableFuture<Long> createReport(
            java.util.UUID authorUuid, String authorName, String body,
            String dimensionId, double x, double y, double z, java.util.UUID targetUuid, String targetName) {
        return this.<Long>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            connection.setAutoCommit(false);
            try {
                long reportId;
                try (var insert = connection.prepareStatement(
                        "INSERT INTO reports(author_uuid, author_name, body, created_at, dimension_id, x, y, z, "
                                + "target_uuid, target_name, status, updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,'OPEN',?)")) {
                    insert.setString(1, authorUuid.toString());
                    insert.setString(2, authorName);
                    insert.setString(3, body);
                    insert.setLong(4, now);
                    insert.setString(5, dimensionId);
                    insert.setDouble(6, x);
                    insert.setDouble(7, y);
                    insert.setDouble(8, z);
                    insert.setString(9, targetUuid == null ? null : targetUuid.toString());
                    insert.setString(10, targetName);
                    insert.setLong(11, now);
                    insert.executeUpdate();
                }
                try (var idStmt = connection.createStatement();
                     var keys = idStmt.executeQuery("SELECT last_insert_rowid()")) {
                    if (!keys.next()) throw new SQLException("Не получен ID созданного репорта");
                    reportId = keys.getLong(1);
                }
                try (var history = connection.prepareStatement(
                        "INSERT INTO report_status_history(report_id, actor_uuid, actor_name, from_status, to_status, changed_at) "
                                + "VALUES(?,?,?,NULL,'OPEN',?)")) {
                    history.setLong(1, reportId);
                    history.setString(2, authorUuid.toString());
                    history.setString(3, authorName);
                    history.setLong(4, now);
                    history.executeUpdate();
                }
                connection.commit();
                return reportId;
            } catch (Exception error) {
                try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
                throw error;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    @Override
    public CompletableFuture<java.util.List<ReportSummary>> listReports(java.util.UUID authorFilterOrNull, int limit) {
        return this.<java.util.List<ReportSummary>>submit(connection -> {
            java.util.List<ReportSummary> result = new java.util.ArrayList<>();
            String sql = "SELECT " + REPORT_COLUMNS + " FROM reports"
                    + (authorFilterOrNull != null ? " WHERE author_uuid = ?" : "")
                    + " ORDER BY id DESC LIMIT ?";
            try (var ps = connection.prepareStatement(sql)) {
                int idx = 1;
                if (authorFilterOrNull != null) {
                    ps.setString(idx++, authorFilterOrNull.toString());
                }
                ps.setInt(idx, limit);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(readReport(rs));
                    }
                }
            }
            return result;
        });
    }

    @Override
    public CompletableFuture<ReportSummary> getReport(long reportId) {
        return submit(connection -> {
            try (var query = connection.prepareStatement(
                    "SELECT " + REPORT_COLUMNS + " FROM reports WHERE id = ?")) {
                query.setLong(1, reportId);
                try (var result = query.executeQuery()) {
                    if (!result.next()) return null;
                    return readReport(result);
                }
            }
        });
    }

    private static ReportSummary readReport(ResultSet result) throws SQLException {
        return new ReportSummary(
                result.getLong("id"), result.getString("author_uuid"), result.getString("author_name"),
                result.getString("body"), result.getString("status"), result.getLong("created_at"),
                result.getString("dimension_id"), result.getDouble("x"), result.getDouble("y"), result.getDouble("z"),
                result.getString("target_uuid"), result.getString("target_name"),
                result.getString("assigned_moderator_uuid"), result.getString("assigned_moderator_name"),
                result.getString("resolved_moderator_uuid"), result.getString("resolved_moderator_name"));
    }

    @Override
    public CompletableFuture<Boolean> updateReportStatus(
            long reportId, java.util.UUID actorUuid, String actorName, String toStatus, String expectedStatus) {
        return this.<Boolean>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            connection.setAutoCommit(false);
            try {
                String fromStatus;
                try (var select = connection.prepareStatement("SELECT status FROM reports WHERE id = ?")) {
                    select.setLong(1, reportId);
                    try (var rs = select.executeQuery()) {
                        if (!rs.next()) {
                            connection.rollback();
                            return false;
                        }
                        fromStatus = rs.getString("status");
                    }
                }
                if (expectedStatus != null && !expectedStatus.equals(fromStatus)) {
                    connection.rollback();
                    return false;
                }
                if (fromStatus.equals(toStatus)) {
                    connection.commit();
                    return true;
                }
                String actorId = actorUuid.toString();
                try (var update = connection.prepareStatement("""
                        UPDATE reports SET status = ?1, updated_at = ?2, version = version + 1,
                            assigned_moderator_uuid = CASE ?1
                                WHEN 'IN_PROGRESS' THEN ?3 WHEN 'OPEN' THEN NULL ELSE assigned_moderator_uuid END,
                            assigned_moderator_name = CASE ?1
                                WHEN 'IN_PROGRESS' THEN ?4 WHEN 'OPEN' THEN NULL ELSE assigned_moderator_name END,
                            resolved_moderator_uuid = CASE ?1 WHEN 'RESOLVED' THEN ?3 END,
                            resolved_moderator_name = CASE ?1 WHEN 'RESOLVED' THEN ?4 END
                        WHERE id = ?5
                        """)) {
                    update.setString(1, toStatus);
                    update.setLong(2, now);
                    update.setString(3, actorId);
                    update.setString(4, actorName);
                    update.setLong(5, reportId);
                    update.executeUpdate();
                }
                try (var history = connection.prepareStatement(
                        "INSERT INTO report_status_history(report_id, actor_uuid, actor_name, from_status, to_status, changed_at) "
                                + "VALUES(?,?,?,?,?,?)")) {
                    history.setLong(1, reportId);
                    history.setString(2, actorId);
                    history.setString(3, actorName);
                    history.setString(4, fromStatus);
                    history.setString(5, toStatus);
                    history.setLong(6, now);
                    history.executeUpdate();
                }
                connection.commit();
                return true;
            } catch (Exception error) {
                try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
                throw error;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Boolean> toggleIgnore(java.util.UUID ownerUuid, java.util.UUID ignoredUuid) {
        return this.<Boolean>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            try (var check = connection.prepareStatement(
                    "SELECT 1 FROM ignored_players WHERE owner_uuid = ? AND ignored_uuid = ?")) {
                check.setString(1, ownerUuid.toString());
                check.setString(2, ignoredUuid.toString());
                try (var rs = check.executeQuery()) {
                    if (rs.next()) {
                        try (var del = connection.prepareStatement(
                                "DELETE FROM ignored_players WHERE owner_uuid = ? AND ignored_uuid = ?")) {
                            del.setString(1, ownerUuid.toString());
                            del.setString(2, ignoredUuid.toString());
                            del.executeUpdate();
                        }
                        return false;
                    }
                }
            }
            try (var ins = connection.prepareStatement(
                    "INSERT INTO ignored_players(owner_uuid, ignored_uuid, created_at) VALUES(?,?,?)")) {
                ins.setString(1, ownerUuid.toString());
                ins.setString(2, ignoredUuid.toString());
                ins.setLong(3, now);
                ins.executeUpdate();
            }
            return true;
        });
    }

    public CompletableFuture<Boolean> isIgnored(java.util.UUID ownerUuid, java.util.UUID targetUuid) {
        return this.<Boolean>submit(connection -> {
            try (var check = connection.prepareStatement(
                    "SELECT 1 FROM ignored_players WHERE owner_uuid = ? AND ignored_uuid = ?")) {
                check.setString(1, ownerUuid.toString());
                check.setString(2, targetUuid.toString());
                try (var rs = check.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }



    public CompletableFuture<ActiveMute> createMute(
            java.util.UUID targetUuid, String targetName,
            java.util.UUID actorUuid, String actorName, String reason, Long durationMillis) {
        return this.<ActiveMute>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            Long expiresAt = durationMillis != null ? now + Math.max(1000L, durationMillis) : null;
            connection.setAutoCommit(false);
            try {
                try (var revoke = connection.prepareStatement(
                        "UPDATE mutes SET revoked_at = ?, revoked_by_uuid = ? WHERE target_uuid = ? AND revoked_at IS NULL")) {
                    revoke.setLong(1, now);
                    revoke.setString(2, actorUuid != null ? actorUuid.toString() : null);
                    revoke.setString(3, targetUuid.toString());
                    revoke.executeUpdate();
                }
                try (var ins = connection.prepareStatement(
                        "INSERT INTO mutes(target_uuid, target_name, actor_uuid, actor_name, reason, issued_at, expires_at) "
                                + "VALUES(?,?,?,?,?,?,?)")) {
                    ins.setString(1, targetUuid.toString());
                    ins.setString(2, targetName);
                    ins.setString(3, actorUuid != null ? actorUuid.toString() : null);
                    ins.setString(4, actorName);
                    ins.setString(5, reason);
                    ins.setLong(6, now);
                    if (expiresAt != null) {
                        ins.setLong(7, expiresAt);
                    } else {
                        ins.setNull(7, java.sql.Types.INTEGER);
                    }
                    ins.executeUpdate();
                }
                connection.commit();
                return new ActiveMute(targetUuid, targetName, actorName, reason, now, expiresAt);
            } catch (Exception error) {
                try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
                throw error;
            } finally {
                connection.setAutoCommit(true);
            }
        });
    }

    public CompletableFuture<Integer> revokeMutes(java.util.UUID targetUuid, java.util.UUID actorUuid) {
        return this.<Integer>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            try (var revoke = connection.prepareStatement(
                    "UPDATE mutes SET revoked_at = ?, revoked_by_uuid = ? "
                            + "WHERE target_uuid = ? AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > ?)")) {
                revoke.setLong(1, now);
                revoke.setString(2, actorUuid != null ? actorUuid.toString() : null);
                revoke.setString(3, targetUuid.toString());
                revoke.setLong(4, now);
                return revoke.executeUpdate();
            }
        });
    }

    public CompletableFuture<java.util.Map<java.util.UUID, ActiveMute>> loadActiveMutes() {
        return this.<java.util.Map<java.util.UUID, ActiveMute>>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            java.util.Map<java.util.UUID, ActiveMute> mutes = new java.util.HashMap<>();
            try (var ps = connection.prepareStatement(
                    "SELECT target_uuid, target_name, actor_name, reason, issued_at, expires_at "
                            + "FROM mutes WHERE revoked_at IS NULL AND (expires_at IS NULL OR expires_at > ?) "
                            + "ORDER BY id ASC")) {
                ps.setLong(1, now);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        java.util.UUID uuid = java.util.UUID.fromString(rs.getString("target_uuid"));
                        long expRaw = rs.getLong("expires_at");
                        Long expiresAt = rs.wasNull() ? null : expRaw;
                        mutes.put(uuid, new ActiveMute(
                                uuid,
                                rs.getString("target_name"),
                                rs.getString("actor_name"),
                                rs.getString("reason"),
                                rs.getLong("issued_at"),
                                expiresAt));
                    }
                }
            }
            return mutes;
        });
    }

    public CompletableFuture<Void> setCustomNickname(
            java.util.UUID playerUuid, String lastKnownName, String nicknameOrNull) {
        return this.<Void>submit(connection -> {
            long now = Instant.now().toEpochMilli();
            try (var ps = connection.prepareStatement(
                    "INSERT INTO player_settings(player_uuid, last_known_name, custom_nickname, updated_at) "
                            + "VALUES(?,?,?,?) "
                            + "ON CONFLICT(player_uuid) DO UPDATE SET "
                            + "last_known_name = excluded.last_known_name, "
                            + "custom_nickname = excluded.custom_nickname, "
                            + "updated_at = excluded.updated_at")) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, lastKnownName);
                if (nicknameOrNull != null) ps.setString(3, nicknameOrNull);
                else ps.setNull(3, java.sql.Types.VARCHAR);
                ps.setLong(4, now);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public CompletableFuture<java.util.Map<java.util.UUID, String>> loadCustomNicknames() {
        return this.<java.util.Map<java.util.UUID, String>>submit(connection -> {
            java.util.Map<java.util.UUID, String> map = new java.util.HashMap<>();
            try (var ps = connection.prepareStatement(
                    "SELECT player_uuid, custom_nickname FROM player_settings WHERE custom_nickname IS NOT NULL");
                 var rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(java.util.UUID.fromString(rs.getString("player_uuid")),
                            rs.getString("custom_nickname"));
                }
            }
            return map;
        });
    }

    @Override
    public void close() {
        CompletableFuture<Void> finished = new CompletableFuture<>();
        synchronized (this) {
            if (closing) return;
            closing = true;
            Runnable close = () -> {
                try {
                    if (connection != null) {
                        try { connection.close(); } finally { connection = null; }
                    }
                    finished.complete(null);
                } catch (Throwable e) { finished.completeExceptionally(e); }
            };
            try { executor.getQueue().put(close); }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Остановка SQLite прервана", error);
            }
            executor.shutdown();
        }
        finished.join();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) throw new IllegalStateException("Поток SQLite не завершился");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Остановка SQLite прервана", error);
        }
    }

    private static int compareVersion(String a, String b) {
        String[] left = a.split("\\."), right = b.split("\\.");
        for (int i = 0; i < Math.max(left.length, right.length); i++) {
            int x = i < left.length ? Integer.parseInt(left[i]) : 0;
            int y = i < right.length ? Integer.parseInt(right[i]) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    @FunctionalInterface
    public interface SqlWork<T> { T run(Connection connection) throws Exception; }
}
