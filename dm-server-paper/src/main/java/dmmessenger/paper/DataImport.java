package dmmessenger.paper;

import dmmessenger.config.ConfigLoader;
import org.sqlite.SQLiteConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.DriverManager;
import java.util.List;

/** Offline, explicit copy into a new installation. Never overwrites or changes the source. */
public final class DataImport {
    private static final List<String> CONFIGS = List.of("config.yml", "channels.yml", "tabs.yml", "messages.yml",
            "reports.yml", "permissions.yml", "messenger.yml", "security.yml");
    private DataImport() { }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException(
                "Stop both servers, then: java -cp <Paper-plugin.jar> dmmessenger.paper.DataImport <source-directory> <new-destination>");
        copy(Path.of(args[0]), Path.of(args[1]));
        System.out.println("DM Messenger import complete. Source was kept; UUIDs, IDs, passwords and recordings were copied.");
    }

    public static void copy(Path source, Path destination) throws Exception {
        source = source.toAbsolutePath().normalize();
        destination = destination.toAbsolutePath().normalize();
        if (destination.startsWith(source) || source.startsWith(destination)) throw new IOException("Directories must be separate");
        rejectLinks(source);
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Source directory missing");
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Destination already exists; no files were replaced");
        Path parent = destination.getParent();
        Files.createDirectories(parent);
        rejectLinks(parent);
        Path stage = Files.createTempDirectory(parent, destination.getFileName() + ".import-");
        boolean installed = false;
        try {
            for (String config : CONFIGS) {
                Path input = source.resolve(config);
                rejectLinks(input);
                Files.copy(input, stage.resolve(config));
            }
            // Validate copies. ConfigLoader can update comments only in the staging directory.
            var snapshot = new ConfigLoader(stage).load();
            if (!"sqlite".equals(snapshot.database().backend()))
                throw new IOException("This directory import requires SQLite. Use DatabaseImport for SQLite to MySQL conversion.");
            Path databaseRelative = Path.of(snapshot.database().file());
            Path originalDatabase = source.resolve(databaseRelative).normalize();
            rejectLinks(originalDatabase);
            if (!Files.isRegularFile(originalDatabase, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Source database missing");
            try (var tree = Files.walk(source)) {
                for (Path input : tree.toList()) {
                    rejectLinks(input);
                    Path relative = source.relativize(input);
                    if (relative.toString().isEmpty() || CONFIGS.contains(relative.toString())) continue;
                    if (input.equals(originalDatabase) || input.toString().equals(originalDatabase + "-wal")
                            || input.toString().equals(originalDatabase + "-shm")) continue;
                    Path output = stage.resolve(relative);
                    if (Files.isDirectory(input, LinkOption.NOFOLLOW_LINKS)) Files.createDirectories(output);
                    else if (Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) Files.copy(input, output);
                    else throw new IOException("Unsupported source entry: " + relative);
                }
            }
            Path copiedDatabase = stage.resolve(databaseRelative);
            Files.createDirectories(copiedDatabase.getParent());
            SQLiteConfig sqlite = new SQLiteConfig();
            sqlite.setReadOnly(true);
            sqlite.setBusyTimeout(5000);
            try (var connection = org.sqlite.JDBC.createConnection("jdbc:sqlite:" + originalDatabase, sqlite.toProperties());
                 var statement = connection.createStatement()) {
                // Online snapshot includes committed WAL pages even after an unclean shutdown.
                statement.execute("VACUUM INTO '" + copiedDatabase.toString().replace("'", "''") + "'");
            }
            try (var connection = org.sqlite.JDBC.createConnection("jdbc:sqlite:" + copiedDatabase, new java.util.Properties());
                 var statement = connection.createStatement(); var rows = statement.executeQuery("PRAGMA integrity_check")) {
                if (!rows.next() || !"ok".equals(rows.getString(1))) throw new IOException("Copied database integrity check failed");
            }
            try { Files.move(stage, destination, StandardCopyOption.ATOMIC_MOVE); }
            catch (java.nio.file.AtomicMoveNotSupportedException unavailable) { Files.move(stage, destination); }
            installed = true;
        } finally {
            if (!installed) {
                // Only remove the exact directory created by this invocation.
                try (var tree = Files.walk(stage)) {
                    for (Path item : tree.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(item);
                }
            }
        }
    }

    private static void rejectLinks(Path path) throws IOException {
        for (Path current = path; current != null; current = current.getParent()) {
            BasicFileAttributes attributes = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || attributes.isOther()) throw new IOException("Linked paths are not imported: " + current);
        }
    }
}
