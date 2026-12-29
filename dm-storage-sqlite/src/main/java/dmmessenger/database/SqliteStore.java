package dmmessenger.database;

import dmmessenger.config.DatabaseOptions;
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
import java.util.concurrent.ConcurrentHashMap;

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
            "/db/migrations/V010__channel_audience.sql",
            "/db/migrations/V011__group_names.sql",
            "/db/migrations/V012__group_voice_mode.sql",
            "/db/migrations/V013__creator_profiles.sql"
    };
    private static final String REPORT_COLUMNS =
            "id, author_uuid, author_name, body, status, created_at, dimension_id, x, y, z, "
                    + "target_uuid, target_name, assigned_moderator_uuid, assigned_moderator_name, "
                    + "resolved_moderator_uuid, resolved_moderator_name";
    private final ThreadPoolExecutor executor;
    private final Path file;
    private final int busyTimeout;
    private final ConnectionFactory connectionFactory;
    private final DatabaseOptions options;
    private final java.util.Set<Thread> workerThreads = ConcurrentHashMap.newKeySet();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private Connection connection;
    private volatile MySqlBackend mysql;
    private volatile boolean initialized;
    private boolean initializing;
    private volatile String engineVersion = "not opened";
    private boolean closing;

    @FunctionalInterface
    public interface ConnectionFactory { Connection open(Path file) throws Exception; }

    public SqliteStore(Path file, int busyTimeout, int queueCapacity) {
        this(file, new DatabaseOptions(file.toString(), busyTimeout, queueCapacity));
    }

    /** Allows an adapter to isolate its JDBC driver from other server plugins. */
    public SqliteStore(Path file, int busyTimeout, int queueCapacity, ConnectionFactory connectionFactory) {
        this(file, new DatabaseOptions(file.toString(), busyTimeout, queueCapacity), connectionFactory);
    }

    public SqliteStore(Path file, DatabaseOptions options) {
        this(file, options, path -> {
            Class.forName("org.sqlite.JDBC");
            return DriverManager.getConnection("jdbc:sqlite:" + path);
        });
    }

    /** The explicit connection factory is used only by the SQLite backend. */
    public SqliteStore(Path file, DatabaseOptions options, ConnectionFactory connectionFactory) {
        this.file = file.toAbsolutePath().normalize();
        this.options = java.util.Objects.requireNonNull(options);
        if (!"sqlite".equals(options.backend()) && !"mysql".equals(options.backend()))
            throw new IllegalArgumentException("Unsupported database backend: " + options.backend());
        if (options.workerThreads() < 1 || options.workerThreads() > 64
                || options.poolSize() < 1 || options.poolSize() > 64
                || options.connectionTimeoutMillis() < 250 || options.connectionTimeoutMillis() > 60_000)
            throw new IllegalArgumentException("Invalid database worker, pool or timeout bounds");
        this.busyTimeout = options.busyTimeoutMillis();
        this.connectionFactory = java.util.Objects.requireNonNull(connectionFactory);
        int workers = "mysql".equals(options.backend()) ? options.workerThreads() : 1;
        this.executor = new ThreadPoolExecutor(workers, workers, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(options.queueCapacity()), task -> {
                    Thread thread = new Thread(task, "dmmessenger-" + options.backend());
                    thread.setDaemon(false);
                    workerThreads.add(thread);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy()) {
            @Override protected void terminated() {
                // ThreadPoolExecutor may enter this hook on an interrupted final
                // worker. Resource shutdown uses interruptible waits internally.
                boolean interrupted = Thread.interrupted();
                try {
                    if (mysql != null) mysql.close();
                    if (connection != null) {
                        try { connection.close(); } finally { connection = null; }
                    }
                    closed.complete(null);
                } catch (Throwable failure) { closed.completeExceptionally(failure); }
                finally { if (interrupted) Thread.currentThread().interrupt(); }
            }
        };
        executor.prestartAllCoreThreads();
    }

    public CompletableFuture<Void> initialize() {
        return execute(c -> {
            synchronized (this) {
                if (initializing) throw new IllegalStateException("Database is already initialized or initialization was attempted");
                initializing = true;
            }
            if ("mysql".equals(options.backend())) {
                MySqlBackend backend = new MySqlBackend(options);
                try {
                    engineVersion = backend.initialize();
                    mysql = backend;
                    initialized = true;
                } catch (Exception | Error failure) {
                    backend.close();
                    throw failure;
                }
                return null;
            }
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
            initialized = true;
            return null;
        }, false, false);
    }

    public <T> CompletableFuture<T> submit(SqlWork<T> work) { return execute(work, true, false); }

    /** Pure queries may use separate repeatable-read MySQL transactions concurrently. */
    public <T> CompletableFuture<T> submitRead(SqlWork<T> work) { return execute(work, true, true); }

    private synchronized <T> CompletableFuture<T> execute(SqlWork<T> work, boolean requireConnection, boolean readOnly) {
        CompletableFuture<T> future = new CompletableFuture<>();
        if (closing) return CompletableFuture.failedFuture(new IllegalStateException("Database is closing"));
        try {
            executor.execute(() -> {
                try {
                    if (requireConnection && !initialized) throw new IllegalStateException("Database is not initialized");
                    if (requireConnection && "mysql".equals(options.backend())) {
                        MySqlBackend backend = mysql;
                        if (backend == null) throw new IllegalStateException("MySQL is not initialized");
                        future.complete(backend.execute(work, readOnly));
                    } else {
                        if (requireConnection && connection == null) throw new IllegalStateException("SQLite ещё не открыт");
                        future.complete(work.run(connection));
                    }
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
            boolean rebuildingGroups = version == 11;
            if (rebuildingGroups) try (var statement = connection.createStatement()) {
                // SQLite requires this outside the transaction when replacing a referenced table.
                statement.execute("PRAGMA foreign_keys=OFF");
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
                if (rebuildingGroups) try (var statement = connection.createStatement(); var violations = statement.executeQuery("PRAGMA foreign_key_check")) {
                    if (violations.next()) throw new SQLException("Group migration would break foreign keys");
                }
                connection.commit();
            } catch (Exception error) {
                try { connection.rollback(); } catch (SQLException rollback) { error.addSuppressed(rollback); }
                throw error;
            } finally {
                connection.setAutoCommit(true);
                if (rebuildingGroups) try (var statement = connection.createStatement()) { statement.execute("PRAGMA foreign_keys=ON"); }
            }
        }
    }

    public String engineVersion() { return engineVersion; }
    public String backendName() { return "mysql".equals(options.backend()) ? "MySQL" : "SQLite"; }
    public String schemaVersion() {
        return "mysql".equals(options.backend()) ? "V004" : String.format(Locale.ROOT, "V%03d", MIGRATIONS.length);
    }
    public String engineDescription() { return backendName() + " " + engineVersion; }

    /** Verify an offline import source without opening it for writes or migrating it. */
    public static void verifyCurrentSqliteSchema(Connection source) throws Exception {
        if (SqlDialect.of(source) != SqlDialect.SQLITE) throw new SQLException("Source must be SQLite");
        int expectedVersion = 1;
        try (var query = source.createStatement();
             var rows = query.executeQuery("SELECT version, checksum FROM schema_migrations ORDER BY version")) {
            while (rows.next()) {
                int version = rows.getInt(1);
                if (version != expectedVersion || version > MIGRATIONS.length)
                    throw new SQLException("Source must have a complete current SQLite migration history");
                try (InputStream resource = SqliteStore.class.getResourceAsStream(MIGRATIONS[version - 1])) {
                    if (resource == null) throw new SQLException("Missing SQLite migration " + version);
                    String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(resource.readAllBytes()));
                    if (!checksum.equals(rows.getString(2))) throw new SQLException("Source SQLite migration checksum mismatch: " + version);
                }
                expectedVersion++;
            }
        }
        if (expectedVersion != MIGRATIONS.length + 1)
            throw new SQLException("Source must have a complete current SQLite migration history");
    }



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
                     var keys = idStmt.executeQuery(SqlDialect.of(connection).lastInsertIdQuery())) {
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
        return this.<java.util.List<ReportSummary>>submitRead(connection -> {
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
        return submitRead(connection -> {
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
                        UPDATE reports SET status = ?, updated_at = ?, version = version + 1,
                            assigned_moderator_uuid = CASE ?
                                WHEN 'IN_PROGRESS' THEN ? WHEN 'OPEN' THEN NULL ELSE assigned_moderator_uuid END,
                            assigned_moderator_name = CASE ?
                                WHEN 'IN_PROGRESS' THEN ? WHEN 'OPEN' THEN NULL ELSE assigned_moderator_name END,
                            resolved_moderator_uuid = CASE ? WHEN 'RESOLVED' THEN ? END,
                            resolved_moderator_name = CASE ? WHEN 'RESOLVED' THEN ? END
                        WHERE id = ? AND status = ?
                        """)) {
                    update.setString(1, toStatus);
                    update.setLong(2, now);
                    update.setString(3, toStatus);
                    update.setString(4, actorId);
                    update.setString(5, toStatus);
                    update.setString(6, actorName);
                    update.setString(7, toStatus);
                    update.setString(8, actorId);
                    update.setString(9, toStatus);
                    update.setString(10, actorName);
                    update.setLong(11, reportId);
                    update.setString(12, fromStatus);
                    if (update.executeUpdate() != 1) {
                        connection.rollback();
                        return false;
                    }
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
        return this.<Boolean>submitRead(connection -> {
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
        return this.<java.util.Map<java.util.UUID, ActiveMute>>submitRead(connection -> {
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
                            + SqlDialect.of(connection).upsert("player_uuid", "last_known_name", "custom_nickname", "updated_at"))) {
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
        return this.<java.util.Map<java.util.UUID, String>>submitRead(connection -> {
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

    /**
     * Drain accepted work and close resources. A database-worker callback only
     * requests shutdown, since waiting for its own worker would deadlock; an
     * external caller can subsequently call close again to await completion.
     */
    @Override
    public void close() {
        synchronized (this) {
            if (!closing) {
                closing = true;
                // shutdown drains accepted work without adding a close task to
                // the bounded queue. Resource closure happens in terminated().
                executor.shutdown();
            }
        }
        // Completion callbacks execute on database workers. They may request
        // shutdown, but must return so their own worker can finish and drain.
        if (workerThreads.contains(Thread.currentThread())) return;
        try {
            closed.get(30, TimeUnit.SECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Database shutdown interrupted", error);
        } catch (java.util.concurrent.ExecutionException error) {
            throw new IllegalStateException("Could not close the database", error.getCause());
        } catch (java.util.concurrent.TimeoutException error) {
            throw new IllegalStateException("Database worker did not finish in 30 seconds; accepted work continues draining", error);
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
