package dmmessenger.database;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
            assertEquals(13, store.submit(c -> {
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

    @Test void shutdownClosesResourcesWithoutTheFinalWorkersInheritedInterrupt() throws Exception {
        var closed = new CompletableFuture<Boolean>();
        var options = new dmmessenger.config.DatabaseOptions("interrupted-close.db", 5000, 64);
        var store = new SqliteStore(directory.resolve(options.file()), options, path -> {
            var actual = DriverManager.getConnection("jdbc:sqlite:" + path);
            return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                    java.sql.Connection.class.getClassLoader(), new Class<?>[] { java.sql.Connection.class },
                    (proxy, method, arguments) -> {
                        if (method.getName().equals("close")) {
                            closed.complete(Thread.currentThread().isInterrupted());
                            // Like pool shutdown, an already-completed wait must
                            // still reject an inherited interrupt.
                            try { new CountDownLatch(0).await(); }
                            finally { actual.close(); }
                            return null;
                        }
                        try { return method.invoke(actual, arguments); }
                        catch (java.lang.reflect.InvocationTargetException failure) { throw failure.getCause(); }
                    });
        });
        try {
            store.initialize().get(5, TimeUnit.SECONDS);
            var request = store.submit(c -> {
                store.close();
                // No queued task remains: getTask exits without clearing this
                // flag before invoking terminated on the final worker.
                Thread.currentThread().interrupt();
                return true;
            });
            assertTrue(request.get(5, TimeUnit.SECONDS));
            store.close();
            assertFalse(closed.get(5, TimeUnit.SECONDS));
        } finally { store.close(); }
    }

    @Test void completionCallbackCanCloseWithAFullQueueWithoutDeadlock() throws Exception {
        var store = new SqliteStore(directory.resolve("callback-close.db"), 5000, 1);
        store.initialize().join();
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            var first = store.submit(c -> {
                running.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test worker timed out");
                return 1;
            });
            assertTrue(running.await(5, TimeUnit.SECONDS));
            // Attach before completion so close executes synchronously on the
            // database worker while its only queue slot is occupied.
            var callback = first.thenRun(store::close);
            var queued = store.submit(c -> {
                try (var statement = c.createStatement()) {
                    statement.executeUpdate("INSERT INTO outbox_events(event_key,event_type,aggregate_id,created_at) "
                            + "VALUES('queued','test','1',1)");
                }
                return 2;
            });
            release.countDown();
            callback.get(5, TimeUnit.SECONDS);
            assertEquals(2, queued.get(5, TimeUnit.SECONDS));
            store.close();
            assertThrows(CompletionException.class, () -> store.submit(c -> 3).join());
        } finally {
            release.countDown();
            store.close();
        }
        try (var reopened = new SqliteStore(directory.resolve("callback-close.db"), 5000, 1)) {
            reopened.initialize().join();
            assertEquals(1, reopened.submitRead(c -> {
                try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM outbox_events")) {
                    rows.next(); return rows.getInt(1);
                }
            }).join());
        }
    }

    @Test void closeWithFullQueueAllowsCompletionCallbacksToSubmitAndObserveRejection() throws Exception {
        var store = new SqliteStore(directory.resolve("full-close.db"), 5000, 1);
        store.initialize().join();
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var first = store.submit(c -> {
            running.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test worker timed out");
            return 1;
        });
        assertTrue(running.await(5, TimeUnit.SECONDS));
        var callback = first.thenCompose(value -> store.submit(c -> 3).handle((result, failure) -> failure));
        var queued = store.submit(c -> 2);
        CompletableFuture<Void> closing = new CompletableFuture<>();
        Thread closer = new Thread(() -> {
            try { store.close(); closing.complete(null); }
            catch (Throwable failure) { closing.completeExceptionally(failure); }
        });
        closer.start();
        try {
            // The closer must have reached its wait with the queue still full.
            // No timing sleep is needed: wait for its observable blocked state.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (closer.getState() != Thread.State.TIMED_WAITING
                    && closer.getState() != Thread.State.WAITING && System.nanoTime() < deadline) Thread.onSpinWait();
            assertTrue(closer.getState() == Thread.State.TIMED_WAITING || closer.getState() == Thread.State.WAITING);
            release.countDown();
            assertNotNull(callback.get(5, TimeUnit.SECONDS));
            assertEquals(2, queued.get(5, TimeUnit.SECONDS));
            closing.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            closer.join(5_000);
            store.close();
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
            assertNull(summary.targetUuid());
            assertNull(summary.targetName());

            assertTrue(store.updateReportStatus(id, author, "muldys", "IN_PROGRESS").join());
            var updated = store.listReports(null, 10).join();
            assertEquals("IN_PROGRESS", updated.getFirst().status());
        }
    }

    @Test void playerReportStoresTargetAndCurrentModerationCycleAcrossReopen() {
        UUID author = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        UUID assigned = UUID.randomUUID();
        UUID resolved = UUID.randomUUID();
        long id;
        try (var store = open()) {
            id = store.createReport(author, "Author", "Spam", "minecraft:overworld", 0, 64, 0,
                    target, "TargetPlayer").join();
            assertTrue(store.updateReportStatus(id, assigned, "AssignedMod", "IN_PROGRESS").join());
            assertTrue(store.updateReportStatus(id, resolved, "ResolvedMod", "RESOLVED").join());
            assertTrue(store.updateReportStatus(id, assigned, "AssignedMod", "RESOLVED").join());
        }
        try (var store = open()) {
            var report = store.getReport(id).join();
            assertEquals(report, store.listReports(author, 1).join().getFirst());
            assertEquals(target.toString(), report.targetUuid());
            assertEquals("TargetPlayer", report.targetName());
            assertEquals(assigned.toString(), report.assignedModeratorUuid());
            assertEquals("AssignedMod", report.assignedModeratorName());
            assertEquals(resolved.toString(), report.resolvedModeratorUuid());
            assertEquals("ResolvedMod", report.resolvedModeratorName());

            assertTrue(store.updateReportStatus(id, resolved, "ResolvedMod", "IN_PROGRESS").join());
            var reassigned = store.getReport(id).join();
            assertEquals(resolved.toString(), reassigned.assignedModeratorUuid());
            assertEquals("ResolvedMod", reassigned.assignedModeratorName());
            assertNull(reassigned.resolvedModeratorUuid());
            assertNull(reassigned.resolvedModeratorName());

            assertTrue(store.updateReportStatus(id, assigned, "AssignedMod", "RESOLVED").join());
            assertTrue(store.updateReportStatus(id, assigned, "AssignedMod", "OPEN").join());
            var reopened = store.getReport(id).join();
            assertNull(reopened.assignedModeratorUuid());
            assertNull(reopened.assignedModeratorName());
            assertNull(reopened.resolvedModeratorUuid());
            assertNull(reopened.resolvedModeratorName());

            assertTrue(store.updateReportStatus(id, resolved, "ResolvedMod", "RESOLVED").join());
            var resolvedDirectly = store.getReport(id).join();
            assertNull(resolvedDirectly.assignedModeratorUuid());
            assertNull(resolvedDirectly.assignedModeratorName());
            assertEquals(resolved.toString(), resolvedDirectly.resolvedModeratorUuid());
            assertEquals("ResolvedMod", resolvedDirectly.resolvedModeratorName());
        }
    }

    @Test void onlyTheFirstModeratorClaimsAnOpenReport() {
        UUID author = UUID.randomUUID();
        UUID firstMod = UUID.randomUUID();
        UUID secondMod = UUID.randomUUID();
        try (var store = open()) {
            long id = store.createReport(author, "Author", "Spam", "minecraft:overworld", 0, 64, 0).join();
            var claim = store.updateReportStatus(id, firstMod, "FirstMod", "IN_PROGRESS", "OPEN");
            var staleClaim = store.updateReportStatus(id, secondMod, "SecondMod", "IN_PROGRESS", "OPEN");
            assertTrue(claim.join());
            assertFalse(staleClaim.join());
            assertTrue(store.updateReportStatus(id, secondMod, "SecondMod", "IN_PROGRESS").join());

            var report = store.getReport(id).join();
            assertEquals("IN_PROGRESS", report.status());
            assertEquals(firstMod.toString(), report.assignedModeratorUuid());
            assertEquals("FirstMod", report.assignedModeratorName());
            assertEquals(2, store.submit(connection -> {
                try (var statement = connection.createStatement();
                     var history = statement.executeQuery("SELECT COUNT(*) FROM report_status_history")) {
                    history.next();
                    return history.getInt(1);
                }
            }).join());
        }
    }

    @Test void migratesExistingReportsUsingOnlyTheLatestModerationCycle() throws Exception {
        try (var store = open()) {
            assertEquals("3.54.1", store.engineVersion());
        }
        Path legacy = directory.resolve("legacy.db");
        try (var files = Files.list(directory)) {
            Path backup = files.filter(path -> path.getFileName().toString().startsWith("dmmessenger.db.before-v009-"))
                    .findFirst().orElseThrow();
            Files.copy(backup, legacy);
        }
        UUID author = UUID.randomUUID();
        UUID oldAssignee = UUID.randomUUID();
        UUID newAssignee = UUID.randomUUID();
        UUID resolver = UUID.randomUUID();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + legacy);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO reports(id, author_uuid, author_name, body, created_at, dimension_id,
                        x, y, z, status, updated_at)
                    VALUES (1, '%1$s', 'Author', 'Original report', 1, 'minecraft:the_nether', 5, 64, -1, 'RESOLVED', 1),
                        (2, '%1$s', 'Author', 'Reopened report', 1, 'minecraft:overworld', 0, 64, 0, 'RESOLVED', 1)
                    """.formatted(author));
            statement.executeUpdate("""
                    INSERT INTO report_status_history(report_id, actor_uuid, actor_name, from_status, to_status, changed_at)
                    VALUES (1, '%1$s', 'Author', NULL, 'OPEN', 1),
                        (1, '%2$s', 'OldAssignee', 'OPEN', 'IN_PROGRESS', 1),
                        (1, '%3$s', 'NewAssignee', 'IN_PROGRESS', 'IN_PROGRESS', 1),
                        (1, '%4$s', 'Resolver', 'IN_PROGRESS', 'RESOLVED', 1),
                        (2, '%1$s', 'Author', NULL, 'OPEN', 1),
                        (2, '%2$s', 'OldAssignee', 'OPEN', 'IN_PROGRESS', 1),
                        (2, '%2$s', 'OldAssignee', 'IN_PROGRESS', 'RESOLVED', 1),
                        (2, '%4$s', 'Resolver', 'RESOLVED', 'OPEN', 1),
                        (2, '%4$s', 'Resolver', 'OPEN', 'RESOLVED', 1)
                    """.formatted(author, oldAssignee, newAssignee, resolver));
        }
        try (var store = new SqliteStore(legacy, 5000, 64)) {
            store.initialize().join();
            var report = store.getReport(1).join();
            assertEquals("Original report", report.body());
            assertEquals("minecraft:the_nether", report.dimensionId());
            assertEquals(5, report.x());
            assertNull(report.targetUuid());
            assertNull(report.targetName());
            assertEquals(newAssignee.toString(), report.assignedModeratorUuid());
            assertEquals("NewAssignee", report.assignedModeratorName());
            assertEquals(resolver.toString(), report.resolvedModeratorUuid());
            assertEquals("Resolver", report.resolvedModeratorName());

            var reopened = store.getReport(2).join();
            assertNull(reopened.assignedModeratorUuid());
            assertNull(reopened.assignedModeratorName());
            assertEquals(resolver.toString(), reopened.resolvedModeratorUuid());
            assertEquals("Resolver", reopened.resolvedModeratorName());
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
