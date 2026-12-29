package dmmessenger.database;

import com.mysql.cj.jdbc.MysqlDataSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dmmessenger.config.DatabaseOptions;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;

/** Pooled MySQL connections with a schema-scoped operation lock for mutations. */
final class MySqlBackend implements AutoCloseable {
    private static final String[] MIGRATIONS = {"/db/mysql/V001__initial.sql", "/db/mysql/V002__group_names.sql", "/db/mysql/V003__group_voice_mode.sql", "/db/mysql/V004__creator_profiles.sql"};
    private final HikariDataSource pool;
    private final String lockName;
    private final int lockTimeoutSeconds;

    /** Connector/J leaves loginTimeout unimplemented, but Hikari uses it when shutting down. */
    // Keep Mysql in the class name: Hikari selects its MySQL network-timeout executor by name.
    static final class MysqlTimeoutDataSource extends MysqlDataSource {
        private static final long serialVersionUID = 1L;
        private volatile int loginTimeoutSeconds;

        MysqlTimeoutDataSource(int loginTimeoutSeconds) throws SQLException {
            setLoginTimeout(loginTimeoutSeconds);
        }

        @Override public void setLoginTimeout(int seconds) throws SQLException {
            if (seconds < 0) throw new SQLException("Login timeout must not be negative");
            loginTimeoutSeconds = seconds;
        }

        @Override public int getLoginTimeout() { return loginTimeoutSeconds; }
    }

    MySqlBackend(DatabaseOptions options) throws Exception {
        MysqlDataSource source = new MysqlTimeoutDataSource(Math.max(1, (options.connectionTimeoutMillis() + 999) / 1000));
        source.setServerName(options.mysqlHost());
        source.setPort(options.mysqlPort());
        source.setDatabaseName(options.mysqlDatabase());
        source.setUser(options.mysqlUsername());
        source.setPassword(options.mysqlPassword());
        source.setSslMode(options.mysqlSslMode());
        source.setCharacterEncoding("UTF-8");
        source.setConnectionCollation("utf8mb4_bin");
        source.setConnectTimeout(options.connectionTimeoutMillis());
        source.setSocketTimeout(30_000);
        source.setAllowMultiQueries(false);
        source.setAllowLoadLocalInfile(false);
        source.setUseServerPrepStmts(true);

        HikariConfig config = new HikariConfig();
        config.setPoolName("dmmessenger-mysql");
        config.setDataSource(source);
        config.setMaximumPoolSize(options.poolSize());
        config.setMinimumIdle(0);
        config.setConnectionTimeout(options.connectionTimeoutMillis());
        config.setValidationTimeout(Math.min(5_000, options.connectionTimeoutMillis()));
        config.setInitializationFailTimeout(options.connectionTimeoutMillis());
        config.setTransactionIsolation("TRANSACTION_REPEATABLE_READ");
        pool = new HikariDataSource(config);
        lockTimeoutSeconds = Math.max(1, (options.connectionTimeoutMillis() + 999) / 1000);
        // The name is bounded to MySQL's 64-character GET_LOCK limit. Lowercase
        // also serializes aliases on servers with case-insensitive schema names.
        lockName = "dm-messenger:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(options.mysqlDatabase().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)), 0, 20);
    }

    String initialize() throws Exception {
        return execute(connection -> {
            var metadata = connection.getMetaData();
            if (!"MySQL".equalsIgnoreCase(metadata.getDatabaseProductName())
                    || metadata.getDatabaseMajorVersion() < 8
                    || metadata.getDatabaseMajorVersion() == 8 && metadata.getDatabaseMinorVersion() < 4)
                throw new SQLException("DM Messenger requires MySQL 8.4 or newer");
            // MySQL DDL commits implicitly. The migration runner records dirty
            // state before DDL and refuses interrupted migrations on reopening.
            connection.setAutoCommit(true);
            migrate(connection);
            return metadata.getDatabaseProductVersion();
        }, false);
    }

    <T> T execute(SqliteStore.SqlWork<T> work, boolean readOnly) throws Exception {
        try (Connection connection = pool.getConnection()) {
            boolean locked = false;
            Throwable operationFailure = null;
            try {
                if (!readOnly) {
                    try (var lock = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
                        lock.setString(1, lockName);
                        lock.setInt(2, lockTimeoutSeconds);
                        try (var result = lock.executeQuery()) {
                            if (!result.next() || result.getInt(1) != 1)
                                throw new SQLException("Timed out waiting for the DM Messenger database operation lock");
                        }
                    }
                    locked = true;
                }
                connection.setReadOnly(readOnly);
                connection.setAutoCommit(false);
                T result = work.run(connection);
                if (!connection.getAutoCommit()) connection.commit();
                return result;
            } catch (Exception | Error failure) {
                operationFailure = failure;
                try { if (!connection.getAutoCommit()) connection.rollback(); }
                catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            } finally {
                // Never return a connection with an active transaction or a
                // named lock to Hikari. A failed cleanup discards it instead.
                try {
                    if (!connection.getAutoCommit()) {
                        connection.rollback();
                        connection.setAutoCommit(true);
                    }
                    if (locked) {
                        try (var release = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
                            release.setString(1, lockName);
                            try (var released = release.executeQuery()) {
                                if (!released.next() || released.getInt(1) != 1)
                                    throw new SQLException("Could not release the DM Messenger database operation lock");
                            }
                        }
                    }
                    connection.setReadOnly(false);
                } catch (SQLException cleanup) {
                    pool.evictConnection(connection);
                    if (operationFailure != null) operationFailure.addSuppressed(cleanup);
                    else throw cleanup;
                }
            }
        }
    }

    private static void migrate(Connection connection) throws Exception {
        String[] scripts = new String[MIGRATIONS.length], checksums = new String[MIGRATIONS.length];
        for (int i = 0; i < MIGRATIONS.length; i++) {
            try (InputStream resource = MySqlBackend.class.getResourceAsStream(MIGRATIONS[i])) {
                if (resource == null) throw new SQLException("Missing MySQL migration " + MIGRATIONS[i]);
                scripts[i] = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
            }
            checksums[i] = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(scripts[i].getBytes(StandardCharsets.UTF_8)));
        }
        try (var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS dm_schema_migrations ("
                    + "version INT PRIMARY KEY, applied_at BIGINT NOT NULL, checksum CHAR(64) NOT NULL, "
                    + "dirty BOOLEAN NOT NULL) ENGINE=InnoDB");
        }
        int applied = 0;
        try (var query = connection.createStatement();
             var rows = query.executeQuery("SELECT version, checksum, dirty FROM dm_schema_migrations ORDER BY version")) {
            while (rows.next()) {
                int version = rows.getInt(1);
                if (version != applied + 1 || version > MIGRATIONS.length) throw new SQLException("Unsupported MySQL schema version");
                if (!checksums[version - 1].equals(rows.getString(2))) throw new SQLException("MySQL migration checksum mismatch: " + version);
                if (rows.getBoolean(3)) throw new SQLException("Interrupted MySQL migration " + version + "; restore a backup or repair the schema before retrying");
                applied++;
            }
        }
        if (applied == 0) {
            // Do not silently adopt tables from another application or a
            // partially imported database and do not overwrite existing data.
            try (var query = connection.prepareStatement("SELECT COUNT(*) FROM information_schema.tables "
                    + "WHERE table_schema = DATABASE() AND table_name <> 'dm_schema_migrations'");
                 var rows = query.executeQuery()) {
                if (!rows.next() || rows.getInt(1) != 0)
                    throw new SQLException("MySQL database must be empty before its first DM Messenger migration");
            }
        }
        for (int i = applied; i < scripts.length; i++) {
            int version = i + 1;
            try (var insert = connection.prepareStatement("INSERT INTO dm_schema_migrations VALUES(?,?,?,TRUE)")) {
                insert.setInt(1, version);
                insert.setLong(2, Instant.now().toEpochMilli());
                insert.setString(3, checksums[i]);
                insert.executeUpdate();
            }
            try (var statement = connection.createStatement()) {
                // The controlled migration contains plain DDL, no procedures,
                // quoted semicolons, triggers or executable comment blocks.
                for (String part : scripts[i].split(";")) if (!part.isBlank()) statement.execute(part);
            }
            verifySchema(connection);
            try (var statement = connection.prepareStatement("UPDATE dm_schema_migrations SET dirty=FALSE WHERE version=?")) {
                statement.setInt(1, version); statement.executeUpdate();
            }
        }
        verifySchema(connection);
    }

    private static void verifySchema(Connection connection) throws SQLException {
        String[] tables = {"player_settings", "ignored_players", "reports", "report_status_history", "report_replies",
                "mutes", "audit_events", "outbox_events", "chat_groups", "chat_group_members", "private_messages",
                "voice_notes", "channel_messages", "channel_message_visibility", "messenger_hidden_messages", "messenger_dialog_state"};
        try (var query = connection.prepareStatement("SELECT engine, table_collation FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name = ?")) {
            for (String table : tables) {
                query.setString(1, table);
                try (var rows = query.executeQuery()) {
                    if (!rows.next() || !"InnoDB".equalsIgnoreCase(rows.getString(1))
                            || !"utf8mb4_bin".equalsIgnoreCase(rows.getString(2)))
                        throw new SQLException("Missing or incompatible MySQL table: " + table);
                }
            }
        }
        // Prepare the final repository projections to catch incomplete imports
        // and externally damaged schemas before accepting work.
        try (var statement = connection.createStatement()) {
            statement.executeQuery("SELECT custom_nickname, private_messages_enabled FROM player_settings WHERE 1=0").close();
            statement.executeQuery("SELECT display_name, chat_color, voice_enabled FROM chat_groups WHERE 1=0").close();
            statement.executeQuery("SELECT moderator FROM chat_group_members WHERE 1=0").close();
            statement.executeQuery("SELECT audience_scoped, voice_id FROM channel_messages WHERE 1=0").close();
            statement.executeQuery("SELECT target_uuid, target_name, assigned_moderator_uuid, assigned_moderator_name, "
                    + "resolved_moderator_uuid, resolved_moderator_name FROM reports WHERE 1=0").close();
        }
    }

    @Override public void close() { pool.close(); }
}
