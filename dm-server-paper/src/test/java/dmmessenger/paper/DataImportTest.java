package dmmessenger.paper;

import dmmessenger.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class DataImportTest {
    @TempDir Path temp;

    @Test void importsCommittedWalRowsVoiceAndExactConfigValuesWithoutChangingSource() throws Exception {
        Path source = temp.resolve("source");
        var config = new ConfigLoader(source).load();
        Path database = source.resolve(config.database().file());
        Files.createDirectories(database.getParent());
        Path voice = source.resolve("voice/test/recording.dmv");
        Files.createDirectories(voice.getParent());
        byte[] audio = {1, 2, 3, 4};
        Files.write(voice, audio);
        UUID id = UUID.randomUUID();
        byte[] originalConfig = Files.readAllBytes(source.resolve("config.yml"));
        try (var live = DriverManager.getConnection("jdbc:sqlite:" + database); var sql = live.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            sql.execute("CREATE TABLE fixture(id INTEGER PRIMARY KEY, uuid TEXT, password_hash TEXT)");
            sql.execute("INSERT INTO fixture VALUES(42, '" + id + "', 'pbkdf2-preserved')");
            Path destination = temp.resolve("imported");
            DataImport.copy(source, destination);
            assertArrayEquals(originalConfig, Files.readAllBytes(source.resolve("config.yml")));
            assertArrayEquals(audio, Files.readAllBytes(destination.resolve("voice/test/recording.dmv")));
            assertFalse(Files.exists(destination.resolve(config.database().file() + "-wal")));
            try (var copied = DriverManager.getConnection("jdbc:sqlite:" + destination.resolve(config.database().file()));
                 var statement = copied.createStatement(); var rows = statement.executeQuery("SELECT * FROM fixture")) {
                assertTrue(rows.next()); assertEquals(42, rows.getLong("id"));
                assertEquals(id.toString(), rows.getString("uuid")); assertEquals("pbkdf2-preserved", rows.getString("password_hash"));
                assertFalse(rows.next());
            }
        }
    }

    @Test void refusesExistingDestinationWithoutReplacingFiles() throws Exception {
        Path source = temp.resolve("source"), destination = temp.resolve("already-used");
        Files.createDirectory(source); Files.createDirectory(destination);
        Files.writeString(destination.resolve("keep"), "untouched");
        assertThrows(java.io.IOException.class, () -> DataImport.copy(source, destination));
        assertEquals("untouched", Files.readString(destination.resolve("keep")));
    }

    @Test void refusesNestedDestinationAndCleansFailedStaging() throws Exception {
        Path source = temp.resolve("source"); Files.createDirectory(source);
        assertThrows(java.io.IOException.class, () -> DataImport.copy(source, source.resolve("nested")));
        assertThrows(Exception.class, () -> DataImport.copy(source, temp.resolve("failed")));
        try (var entries = Files.list(temp)) { assertEquals(java.util.List.of(source), entries.toList()); }
    }
}
