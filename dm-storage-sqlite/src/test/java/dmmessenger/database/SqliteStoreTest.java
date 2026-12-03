package dmmessenger.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.*;

class SqliteStoreTest {
    @TempDir Path directory;

    private SqliteStore open() {
        var store = new SqliteStore(directory.resolve("dmmessenger.db"), 5000, 64);
        store.initialize().join();
        return store;
    }

    @Test void migratesAndLoadsActualJniEngine() {
        try (var store = open()) {
            assertEquals("3.54.1", store.engineVersion());
            assertEquals(8, store.submit(c -> {
                try (var s = c.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM schema_migrations")) {
                    r.next(); return r.getInt(1);
                }
            }).join());
        }
    }

    @Test void dataSurvivesReopenAndMigrationIsNotRepeated() {
        String uuid = UUID.randomUUID().toString();
        try (var store = open()) {
            store.submit(c -> {
                try (var insert = c.prepareStatement("INSERT INTO player_settings(player_uuid,last_known_name,updated_at) VALUES(?,?,?)")) {
                    insert.setString(1, uuid); insert.setString(2, "TestPlayer"); insert.setLong(3, 1);
                    insert.executeUpdate(); return null;
                }
            }).join();
        }
        try (var store = open()) {
            assertEquals("TestPlayer", store.submit(c -> {
                try (var query = c.prepareStatement("SELECT last_known_name FROM player_settings WHERE player_uuid=?")) {
                    query.setString(1, uuid);
                    try (var result = query.executeQuery()) { result.next(); return result.getString(1); }
                }
            }).join());
        }
    }

    @Test void staleStatusUpdateCannotOverwriteAnotherDecision() {
        try (var store = open()) {
            int result = store.submit(c -> {
                try (var s = c.createStatement()) {
                    s.executeUpdate("INSERT INTO reports(author_uuid,author_name,body,created_at,dimension_id,x,y,z,updated_at) VALUES('" + UUID.randomUUID() + "','Tester','test',1,'minecraft:overworld',0,70,0,1)");
                    assertEquals(1, s.executeUpdate("UPDATE reports SET status='IN_PROGRESS',version=version+1 WHERE id=1 AND version=0"));
                    return s.executeUpdate("UPDATE reports SET status='RESOLVED',version=version+1 WHERE id=1 AND version=0");
                }
            }).join();
            assertEquals(0, result);
        }
    }

    @Test void foreignKeysAreEnabledOnTheRealConnection() {
        try (var store = open()) {
            assertThrows(CompletionException.class, () -> store.submit(c -> {
                try (var s = c.createStatement()) {
                    return s.executeUpdate("INSERT INTO report_replies(report_id,author_uuid,author_name,body,created_at) VALUES(999,'" + UUID.randomUUID() + "','Tester','test',1)");
                }
            }).join());
        }
    }

    @Test void rejectsChangedChecksumWithoutModifyingExistingData() {
        try (var store = open()) {
            store.submit(c -> {
                try (var s = c.createStatement()) { s.executeUpdate("UPDATE schema_migrations SET checksum='tampered'"); }
                return null;
            }).join();
        }
        var store = new SqliteStore(directory.resolve("dmmessenger.db"), 5000, 64);
        try { assertThrows(CompletionException.class, () -> store.initialize().join()); }
        finally { store.close(); }
    }

    @Test void shutdownDrainsAcceptedWritesAndRejectsNewTasks() {
        var store = open();
        var write = store.submit(c -> {
            try (var s = c.createStatement()) { s.executeUpdate("INSERT INTO outbox_events(event_key,event_type,aggregate_id,created_at) VALUES('test','test','1',1)"); }
            return true;
        });
        store.close();
        assertTrue(write.join());
        assertThrows(CompletionException.class, () -> store.submit(c -> 1).join());
        try (var reopened = open()) {
            assertEquals(1, reopened.submit(c -> {
                try (var s = c.createStatement(); var r = s.executeQuery("SELECT COUNT(*) FROM outbox_events")) {
                    r.next(); return r.getInt(1);
                }
            }).join());
        }
    }

    @Test void reportsStoreCoordinatesAndTransitionStatuses() {
        UUID author = UUID.randomUUID();
        try (var store = open()) {
            long id = store.createReport(author, "muldys", "Баг с чатом", "minecraft:overworld", 12.5, 64.0, -30.25).join();
            var list = store.listReports(author, 10).join();
            assertEquals(1, list.size());
            var summary = list.getFirst();
            assertEquals(id, summary.id());
            assertEquals(author.toString(), summary.authorUuid());
            assertEquals("OPEN", summary.status());
            assertEquals("minecraft:overworld", summary.dimensionId());
            assertEquals(12.5, summary.x());

            assertTrue(store.updateReportStatus(id, author, "muldys", "IN_PROGRESS").join());
            var updated = store.listReports(null, 10).join();
            assertEquals("IN_PROGRESS", updated.getFirst().status());
        }
    }

    @Test void mutesPersistAcrossReopenAndCanBeRevoked() {
        UUID target = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        try (var store = open()) {
            var active = store.createMute(target, "TargetPlayer", actor, "Admin", "флуд", 60_000L).join();
            assertEquals("TargetPlayer", active.targetName());
            assertEquals("флуд", active.reason());
        }
        try (var reopened = open()) {
            var loaded = reopened.loadActiveMutes().join();
            assertTrue(loaded.containsKey(target));
            assertEquals("флуд", loaded.get(target).reason());

            int revoked = reopened.revokeMutes(target, actor).join();
            assertEquals(1, revoked);
            assertTrue(reopened.loadActiveMutes().join().isEmpty());
        }
    }

    @Test void ignoreTogglePersistsAndRemoves() {
        UUID owner = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        try (var store = open()) {
            assertFalse(store.isIgnored(owner, target).join());
            assertTrue(store.toggleIgnore(owner, target).join());
            assertTrue(store.isIgnored(owner, target).join());
            assertFalse(store.toggleIgnore(owner, target).join());
            assertFalse(store.isIgnored(owner, target).join());
        }
    }

    @Test void findsOldReportByIdOutsideTheLatestListAndPreservesLocationAndStatus() {
        UUID author = UUID.randomUUID();
        try (var store = open()) {
            long first = store.createReport(author, "Author", "old report", "minecraft:the_nether", 12.5, 75.0, -3.25).join();
            assertTrue(store.updateReportStatus(first, author, "Author", "IN_PROGRESS").join());
            long latest = store.createReport(author, "Author", "latest report", "minecraft:overworld", 0, 64, 0).join();
            assertEquals(latest, store.listReports(null, 1).join().getFirst().id());
            var old = store.getReport(first).join();
            assertEquals(first, old.id());
            assertEquals(author.toString(), old.authorUuid());
            assertEquals("old report", old.body());
            assertEquals("IN_PROGRESS", old.status());
            assertEquals("minecraft:the_nether", old.dimensionId());
            assertEquals(12.5, old.x());
            assertEquals(75.0, old.y());
            assertEquals(-3.25, old.z());
            assertNull(store.getReport(latest + 1).join());
        }
    }

    @Test void customNicknamePersistsAcrossReopenAndCanBeReset() {
        UUID player = UUID.randomUUID();
        try (var store = open()) {
            store.setCustomNickname(player, "muldys", "&bSuperMuldys").join();
        }
        try (var reopened = open()) {
            var loaded = reopened.loadCustomNicknames().join();
            assertEquals("&bSuperMuldys", loaded.get(player));
            reopened.setCustomNickname(player, "muldys", null).join();
            assertTrue(reopened.loadCustomNicknames().join().isEmpty());
        }
    }
}
