package dmmessenger.database;

import dmmessenger.config.ConfigLoader;
import org.sqlite.SQLiteConfig;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Explicit offline copy from a current SQLite database into an empty MySQL installation. */
public final class DatabaseImport {
    private static final List<String> TABLES = List.of("player_settings", "ignored_players", "reports",
            "report_status_history", "report_replies", "mutes", "audit_events", "outbox_events",
            "chat_groups", "chat_group_members", "voice_notes", "private_messages", "channel_messages",
            "channel_message_visibility", "messenger_hidden_messages", "messenger_dialog_state",
            "creator_profiles", "creator_link_requests");

    private DatabaseImport() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException(
                "Stop DM Messenger first. Usage: java -cp <Paper-JAR> dmmessenger.database.DatabaseImport <config-directory> <source-sqlite-file>");
        Path directory = Path.of(args[0]).toAbsolutePath().normalize();
        var options = new ConfigLoader(directory).load().database();
        if (!"mysql".equals(options.backend())) throw new IllegalArgumentException("Set database.type to mysql in the target config first");
        try (SqliteStore target = new SqliteStore(directory.resolve(options.file()), options)) {
            target.initialize().join();
            Map<String, Long> counts = copy(Path.of(args[1]), target);
            counts.forEach((table, rows) -> System.out.println(table + ": " + rows));
            System.out.println("Import complete. Source SQLite and voice files were kept unchanged. Keep using the same voice directory.");
        }
    }

    public static Map<String, Long> copy(Path sourceFile, SqliteStore target) {
        Path file = sourceFile.toAbsolutePath().normalize();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException("Source SQLite file does not exist or is linked");
        for (Path parent = file; parent != null; parent = parent.getParent())
            if (Files.isSymbolicLink(parent)) throw new IllegalArgumentException("Linked source paths are not imported");
        return target.submit(destination -> {
            if (!"MySQL".equalsIgnoreCase(destination.getMetaData().getDatabaseProductName()))
                throw new SQLException("Destination must be MySQL");
            for (String table : TABLES) {
                try (var statement = destination.createStatement(); var rows = statement.executeQuery("SELECT 1 FROM " + table + " LIMIT 1")) {
                    if (rows.next()) throw new SQLException("Destination is not empty; nothing was imported");
                }
            }
            SQLiteConfig config = new SQLiteConfig();
            config.setReadOnly(true);
            try (Connection source = org.sqlite.JDBC.createConnection("jdbc:sqlite:" + file, config.toProperties())) {
                source.setAutoCommit(false);
                try (var statement = source.createStatement(); var check = statement.executeQuery("PRAGMA integrity_check")) {
                    if (!check.next() || !"ok".equals(check.getString(1))) throw new SQLException("Source SQLite integrity check failed");
                }
                SqliteStore.verifyCurrentSqliteSchema(source);
                Map<String, Long> counts = new LinkedHashMap<>();
                for (String table : TABLES) counts.put(table, copyTable(source, destination, table));
                return Map.copyOf(counts);
            }
        }).join();
    }

    private static long copyTable(Connection source, Connection target, String table) throws SQLException {
        try (var statement = source.createStatement(); var rows = statement.executeQuery("SELECT * FROM " + table)) {
            var metadata = rows.getMetaData();
            List<String> columns = new ArrayList<>();
            for (int i = 1; i <= metadata.getColumnCount(); i++) {
                String name = metadata.getColumnName(i);
                if (!name.matches("[a-z_]+")) throw new SQLException("Unexpected source column");
                columns.add("`" + name + "`");
            }
            String sql = "INSERT INTO " + table + " (" + String.join(",", columns) + ") VALUES ("
                    + String.join(",", java.util.Collections.nCopies(columns.size(), "?")) + ")";
            try (var insert = target.prepareStatement(sql)) {
                long count = 0;
                while (rows.next()) {
                    for (int column = 1; column <= columns.size(); column++) insert.setObject(column, rows.getObject(column));
                    insert.addBatch();
                    if (++count % 100 == 0) insert.executeBatch();
                }
                if (count % 100 != 0) insert.executeBatch();
                return count;
            }
        }
    }
}
