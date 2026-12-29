package dmmessenger.database;

import dmmessenger.config.DatabaseOptions;
import dmmessenger.groups.GroupStore;
import dmmessenger.messenger.MessengerStore;
import dmmessenger.creators.CreatorPlatform;
import dmmessenger.creators.CreatorService;
import dmmessenger.creators.SqlCreatorStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in destructive integration tests, restricted to an explicitly named disposable schema. */
@EnabledIfEnvironmentVariable(named = "DMM_MYSQL_INTEGRATION", matches = "true")
@Timeout(45)
class MysqlRepositoryIntegrationTest {
    @TempDir Path directory;
    private DatabaseOptions options;

    @BeforeEach
    void resetDisposableSchema() throws Exception {
        String database = required("DMM_MYSQL_TEST_DATABASE");
        if (!database.matches("dmmessenger_test_[a-zA-Z0-9_]+"))
            throw new IllegalArgumentException("MySQL integration schema must start with dmmessenger_test_");
        options = new DatabaseOptions("unused.db", 5000, 64, "mysql",
                System.getenv().getOrDefault("DMM_MYSQL_TEST_HOST", "127.0.0.1"),
                Integer.parseInt(System.getenv().getOrDefault("DMM_MYSQL_TEST_PORT", "3307")),
                database, required("DMM_MYSQL_TEST_USER"), required("DMM_MYSQL_TEST_PASSWORD"),
                System.getenv().getOrDefault("DMM_MYSQL_TEST_SSL_MODE", "REQUIRED"), 2, 2, 2000);
        try (Connection connection = directConnection(); var statement = connection.createStatement()) {
            var tables = new ArrayList<String>();
            try (var rows = statement.executeQuery("SHOW TABLES")) {
                while (rows.next()) {
                    String table = rows.getString(1);
                    if (!table.matches("[a-zA-Z0-9_]+")) throw new SQLException("Unexpected test table name");
                    tables.add(table);
                }
            }
            statement.execute("SET FOREIGN_KEY_CHECKS=0");
            try {
                for (String table : tables) statement.execute("DROP TABLE `" + table + "`");
            } finally { statement.execute("SET FOREIGN_KEY_CHECKS=1"); }
        }
    }

    @Test
    void switchingBackendsKeepsEachHistoryAndDoesNotTouchTheSqliteFile() throws Exception {
        Path sqliteFile = directory.resolve("separate-sqlite.db");
        UUID author = UUID.randomUUID();
        long sqliteReport;
        try (var sqlite = new SqliteStore(sqliteFile, 5000, 64)) {
            await(sqlite.initialize());
            sqliteReport = await(sqlite.createReport(author, "Author", "SQLite history", "minecraft:overworld", 0, 64, 0));
        }
        byte[] before = Files.readAllBytes(sqliteFile);
        long mysqlReport;
        // Deliberately pass the existing SQLite path to the MySQL backend.
        // It must use only its configured MySQL schema, with no automatic import.
        try (var mysql = new SqliteStore(sqliteFile, options)) {
            await(mysql.initialize());
            assertEquals(0, count(mysql, "reports"));
            mysqlReport = await(mysql.createReport(author, "Author", "MySQL history", "minecraft:overworld", 0, 64, 0));
        }
        assertArrayEquals(before, Files.readAllBytes(sqliteFile));
        try (var sqlite = new SqliteStore(sqliteFile, 5000, 64)) {
            await(sqlite.initialize());
            assertEquals(1, count(sqlite, "reports"));
            assertEquals("SQLite history", await(sqlite.getReport(sqliteReport)).body());
        }
        try (var mysql = new SqliteStore(sqliteFile, options)) {
            await(mysql.initialize());
            assertEquals(1, count(mysql, "reports"));
            assertEquals("MySQL history", await(mysql.getReport(mysqlReport)).body());
        }
    }

    @Test
    void migrationsMatchSqliteColumnsAndDataSurvivesReopen() throws Exception {
        UUID author = UUID.randomUUID();
        long report;
        List<String> migrations;
        try (var mysql = open(); var sqlite = new SqliteStore(directory.resolve("parity.db"), 5000, 64)) {
            await(sqlite.initialize());
            assertEquals("MySQL", mysql.backendName());
            assertEquals("V004", mysql.schemaVersion());
            assertEquals("MySQL " + mysql.engineVersion(), mysql.engineDescription());
            assertEquals("SQLite", sqlite.backendName());
            assertEquals("V013", sqlite.schemaVersion());
            assertEquals("SQLite " + sqlite.engineVersion(), sqlite.engineDescription());
            migrations = versions(mysql, "dm_schema_migrations");
            assertEquals(List.of("1", "2", "3", "4"), migrations);
            assertEquals(13, versions(sqlite, "schema_migrations").size());
            for (String table : List.of("reports", "chat_groups", "chat_group_members", "private_messages",
                    "channel_messages", "voice_notes", "messenger_dialog_state", "creator_profiles", "creator_link_requests"))
                assertEquals(columns(sqlite, table), columns(mysql, table), table);
            report = await(mysql.createReport(author, "Author", "Unicode: Привет \uD83C\uDF0D",
                    "minecraft:overworld", 1.5, 64, -2.25));
        }
        try (var mysql = open()) {
            assertEquals(migrations, versions(mysql, "dm_schema_migrations"));
            assertEquals("Unicode: Привет \uD83C\uDF0D", await(mysql.getReport(report)).body());
            assertEquals(author.toString(), await(mysql.getReport(report)).authorUuid());
        }
    }

    @Test
    void sqliteImportPreservesIdsAuthorizationAndSourceAndRefusesNonemptyTarget() throws Exception {
        Path sourceFile = directory.resolve("source.db");
        UUID author = UUID.randomUUID(), member = UUID.randomUUID(), outsider = UUID.randomUUID();
        long report, group, voice, message;
        try (var source = new SqliteStore(sourceFile, 5000, 64); var groups = new GroupStore(source)) {
            await(source.initialize());
            report = await(source.createReport(author, "Author", "Preserved report", "minecraft:overworld", 1, 64, 2));
            await(source.updateReportStatus(report, author, "Author", "IN_PROGRESS"));
            await(source.toggleIgnore(member, outsider));
            await(source.createMute(outsider, "Outsider", author, "Author", "preserved", null));
            await(source.setCustomNickname(member, "Member", "Preserved nickname"));
            var creators = new SqlCreatorStore(source);
            await(creators.setPrefix(member, "Member", "<red>[Creator]</red>"));
            await(creators.requestLink(member, "Member", CreatorPlatform.TWITCH, "https://twitch.tv/imported_creator"));
            await(creators.confirmLink(CreatorPlatform.TWITCH, "Member"));
            await(creators.setLive(member, "Member", CreatorPlatform.TWITCH, true));
            await(creators.requestLink(member, "Member", CreatorPlatform.YOUTUBE, "https://youtube.com/@PendingCreator"));
            group = await(groups.createGroup(author, "Author", "Imported", "")).details().id();
            assertTrue(await(groups.joinGroup(group, member, "Member", "")).ok());
            var messages = new MessengerStore(source);
            voice = await(messages.saveVoiceNote(author, "preserved.dmv", 1500, 40));
            message = await(messages.saveMessage(author, "Author", member, "Member", "Preserved message", voice, 1500, false)).id();
            await(messages.saveChannelVoice("group", Long.toString(group), "group", author, "Author", voice, 1500,
                    List.of(author, member)));
        }
        byte[] sourceBefore = Files.readAllBytes(sourceFile);
        try (var target = open(); var groups = new GroupStore(target)) {
            var imported = DatabaseImport.copy(sourceFile, target);
            assertEquals(18, imported.size());
            assertEquals(1L, imported.get("reports"));
            assertEquals(1L, imported.get("private_messages"));
            assertEquals(2L, imported.get("chat_group_members"));
            assertEquals("Preserved report", await(target.getReport(report)).body());
            assertEquals("Preserved nickname", await(target.loadCustomNicknames()).get(member));
            var creators = new SqlCreatorStore(target);
            var importedCreator = await(creators.loadProfiles()).get(member);
            assertEquals("<red>[Creator]</red>", importedCreator.customPrefix());
            assertEquals("https://www.twitch.tv/imported_creator", importedCreator.twitchUrl());
            assertTrue(importedCreator.twitchLive());
            assertEquals("https://www.youtube.com/@PendingCreator", await(creators.pending(CreatorPlatform.YOUTUBE)).getFirst().url());
            assertTrue(await(target.loadActiveMutes()).containsKey(outsider));
            assertTrue(await(target.isIgnored(member, outsider)));
            assertEquals(Set.of(author, member), Set.copyOf(await(groups.getGroupMemberUuids(group))));
            var messages = new MessengerStore(target);
            assertEquals(message, await(messages.loadHistory(member, author, 0, 10)).getFirst().id());
            assertNotNull(await(messages.getAuthorizedVoiceNote(voice, member)));
            assertNull(await(messages.getAuthorizedVoiceNote(voice, outsider)));
            assertThrows(CompletionException.class, () -> DatabaseImport.copy(sourceFile, target));
            assertEquals(1, count(target, "private_messages"));
            assertEquals(1, count(target, "reports"));
            assertEquals("Preserved report", await(target.getReport(report)).body());
            long nextReport = await(target.createReport(author, "Author", "After import", "minecraft:overworld", 0, 64, 0));
            assertTrue(nextReport > report);
        }
        assertArrayEquals(sourceBefore, Files.readAllBytes(sourceFile));
    }

    @Test
    void refusesDirtyOrChangedMigrationsWithoutChangingExistingRows() throws Exception {
        long report;
        try (var db = open()) {
            report = await(db.createReport(UUID.randomUUID(), "Author", "keep", "minecraft:overworld", 0, 64, 0));
            await(db.submit(c -> {
                try (var statement = c.createStatement()) {
                    statement.executeUpdate("UPDATE dm_schema_migrations SET dirty=TRUE");
                }
                return null;
            }));
        }
        assertThrows(ExecutionException.class, this::open);
        try (var connection = directConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE dm_schema_migrations SET dirty=FALSE,checksum='tampered'");
        }
        assertThrows(ExecutionException.class, this::open);
        try (var connection = directConnection(); var query = connection.prepareStatement("SELECT body FROM reports WHERE id=?")) {
            query.setLong(1, report);
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals("keep", rows.getString(1));
            }
        }
    }

    @Test
    void groupOwnershipMembershipAndVoiceAuthorizationPersist() throws Exception {
        UUID owner = UUID.randomUUID(), member = UUID.randomUUID(), outsider = UUID.randomUUID();
        long group;
        long voice;
        try (var db = open(); var groups = new GroupStore(db)) {
            var created = await(groups.createGroup(owner, "Owner", "MysqlClub", ""));
            assertTrue(created.ok());
            group = created.details().id();
            assertFalse(await(groups.createGroup(outsider, "Outsider", "mysqlclub", "")).ok());
            assertTrue(await(groups.joinGroup(group, member, "Member", "")).ok());
            assertFalse(await(groups.renameGroup(group, member, "Denied")).ok());
            assertFalse(await(groups.deleteGroup(group, outsider)).ok());
            assertTrue(await(groups.renameGroup(group, owner, "Renamed")).ok());
            var messages = new MessengerStore(db);
            voice = await(messages.saveVoiceNote(owner, "group.dmv", 1200, 16));
            await(messages.saveChannelVoice("group", Long.toString(group), "group", owner, "Owner",
                    voice, 1200, List.of(owner, member)));
            assertNotNull(await(messages.getAuthorizedVoiceNote(voice, member)));
            assertNull(await(messages.getAuthorizedVoiceNote(voice, outsider)));
            assertTrue(await(groups.kickMember(group, owner, member)).ok());
            assertNull(await(messages.getAuthorizedVoiceNote(voice, member)));
            assertTrue(await(messages.loadChannelHistory(member, "group:" + group, 0, 10)).isEmpty());
        }
        try (var db = open(); var groups = new GroupStore(db)) {
            assertEquals("Renamed", await(groups.getGroupDetails(group)).name());
            assertEquals(List.of(owner), await(groups.getGroupMemberUuids(group)));
            assertTrue(await(groups.deleteGroup(group, owner)).ok());
            assertNull(await(groups.getGroupDetails(group)));
        }
    }

    @Test
    void messagesEnforcePrivateParticipantsAndRecordedChannelAudience() throws Exception {
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(), outsider = UUID.randomUUID();
        try (var db = open()) {
            var messages = new MessengerStore(db);
            long voice = await(messages.saveVoiceNote(alice, "private.dmv", 2000, 32));
            var first = await(messages.saveMessage(alice, "Alice", bob, "Bob", "hello", voice, 2000, false));
            assertEquals(1, await(messages.countTotalUnread(bob)));
            assertTrue(await(messages.loadHistory(outsider, bob, 0, 10)).isEmpty());
            assertNotNull(await(messages.getAuthorizedVoiceNote(voice, bob)));
            assertNull(await(messages.getAuthorizedVoiceNote(voice, outsider)));
            assertNull(await(messages.deletePrivateMessageForAll(outsider, first.id())));
            await(messages.hideMessageForMe(outsider, bob.toString(), first.id()));
            assertEquals(1, await(messages.loadHistory(bob, alice, 0, 10)).size());
            assertEquals(1, await(messages.markDialogRead(bob, alice)));
            assertEquals(0, await(messages.countTotalUnread(bob)));
            assertEquals(bob, await(messages.deletePrivateMessageForAll(alice, first.id())));
            assertTrue(await(messages.loadHistory(bob, alice, 0, 10)).isEmpty());

            var global = await(messages.saveChannelMessage("general", "general", "global", alice, "Alice",
                    "audience", List.of(bob)));
            await(messages.saveChannelMessage("general", "general", "staff", alice, "Alice", "staff", List.of(bob)));
            assertTrue(await(messages.loadChannelHistory(outsider, "general", 0, 10)).isEmpty());
            assertEquals(List.of(global), await(messages.loadChannelHistory(bob, "general", 0, 10, Set.of("global"))));
            await(messages.markChannelRead(bob, "general", Set.of("global")));
            assertEquals(1, await(messages.loadChannelDialogSummary(bob, "general")).unreadCount());
            await(messages.hideMessageForMe(bob, "general", global.id(), Set.of("global")));
            assertEquals(1, await(messages.loadChannelHistory(bob, "general", 0, 10)).size());
            await(messages.clearOrDeleteDialog(bob, "general", true));
            assertTrue(await(messages.loadChannelDialogSummary(bob, "general")).hidden());
            var next = await(messages.saveChannelMessage("general", "general", "global", alice, "Alice",
                    "new audience message", List.of(bob)));
            assertFalse(await(messages.loadChannelDialogSummary(bob, "general")).hidden());
            assertEquals(List.of(next), await(messages.loadChannelHistory(bob, "general", 0, 10)));
            assertTrue(await(messages.loadChannelHistory(outsider, "general", 0, 10)).isEmpty());
            await(messages.setPmEnabled(bob, "Bob", false));
            assertEquals(Boolean.FALSE, await(messages.loadPmSettings()).get(bob));
            assertEquals(bob, await(messages.findKnownPlayer("Bob")).uuid());
        }
    }

    @Test
    void moderationUsesConditionalUpdatesAndPersistsSettings() throws Exception {
        UUID author = UUID.randomUUID(), target = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        long report;
        try (var db = open()) {
            report = await(db.createReport(author, "Author", "Report", "minecraft:overworld", 1, 64, 2, target, "Target"));
            assertTrue(await(db.updateReportStatus(report, first, "First", "IN_PROGRESS", "OPEN")));
            assertFalse(await(db.updateReportStatus(report, second, "Second", "IN_PROGRESS", "OPEN")));
            assertTrue(await(db.updateReportStatus(report, second, "Second", "RESOLVED", "IN_PROGRESS")));
            assertTrue(await(db.toggleIgnore(author, target)));
            assertTrue(await(db.isIgnored(author, target)));
            await(db.createMute(target, "Target", first, "First", "reason", null));
            await(db.setCustomNickname(target, "Target", "Nickname"));
        }
        try (var db = open()) {
            var saved = await(db.getReport(report));
            assertEquals("RESOLVED", saved.status());
            assertEquals(first.toString(), saved.assignedModeratorUuid());
            assertEquals(second.toString(), saved.resolvedModeratorUuid());
            assertEquals(target.toString(), saved.targetUuid());
            assertEquals(1, await(db.listReports(author, 10)).size());
            assertEquals("Nickname", await(db.loadCustomNicknames()).get(target));
            assertTrue(await(db.loadActiveMutes()).containsKey(target));
            assertEquals(1, await(db.revokeMutes(target, first)));
            assertFalse(await(db.loadActiveMutes()).containsKey(target));
            assertFalse(await(db.toggleIgnore(author, target)));
        }
    }

    @Test
    void parallelWritesUseBoundedPoolWithoutLosingGeneratedIds() throws Exception {
        try (var db = open()) {
            var writes = new ArrayList<CompletableFuture<Long>>();
            for (int i = 0; i < 32; i++)
                writes.add(db.createReport(UUID.randomUUID(), "Author", "parallel-" + i, "minecraft:overworld", i, 64, 0));
            await(CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)));
            var ids = new HashSet<Long>();
            for (var write : writes) ids.add(await(write));
            assertEquals(32, ids.size());
            assertEquals(32, await(db.listReports(null, 64)).size());
            long active = await(db.submit(c -> {
                try (var s = c.createStatement(); var rows = s.executeQuery("SELECT COUNT(*) FROM information_schema.processlist WHERE USER=CURRENT_USER() OR USER=SUBSTRING_INDEX(CURRENT_USER(),'@',1)")) {
                    rows.next(); return rows.getLong(1);
                }
            }));
            assertTrue(active >= 1 && active <= options.poolSize(), "connection pool exceeded configured capacity");
        }
    }

    @Test
    void failedTransactionRollsBackAndDoesNotContaminateTheNextBorrower() throws Exception {
        try (var db = open()) {
            var failed = db.submit(c -> {
                c.setAutoCommit(false);
                try (var statement = c.createStatement()) {
                    statement.executeUpdate("INSERT INTO outbox_events(event_key,event_type,aggregate_id,created_at) VALUES('rolled-back','test','1',1)");
                }
                throw new SQLException("deliberate integration-test rollback");
            });
            assertThrows(ExecutionException.class, () -> await(failed));
            assertEquals(0, count(db, "outbox_events"));
            await(db.submit(c -> {
                try (var statement = c.createStatement()) {
                    statement.executeUpdate("INSERT INTO outbox_events(event_key,event_type,aggregate_id,created_at) VALUES('committed','test','1',1)");
                }
                return null;
            }));
            assertEquals(1, count(db, "outbox_events"));
            assertThrows(ExecutionException.class, () -> await(db.submit(c -> {
                try (var statement = c.createStatement()) {
                    return statement.executeUpdate("INSERT INTO report_replies(report_id,author_uuid,author_name,body,created_at) VALUES(999,'00000000-0000-0000-0000-000000000001','Test','foreign-key',1)");
                }
            })));
            assertEquals(0, count(db, "report_replies"));
        }
    }

    @Test
    void boundedQueueRejectsOverflowAndShutdownDrainsAcceptedWrites() throws Exception {
        DatabaseOptions bounded = new DatabaseOptions(options.file(), options.busyTimeoutMillis(), 2, "mysql",
                options.mysqlHost(), options.mysqlPort(), options.mysqlDatabase(), options.mysqlUsername(),
                options.mysqlPassword(), options.mysqlSslMode(), 2, 2, 2000);
        var db = open(bounded);
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var blockers = new ArrayList<CompletableFuture<Void>>();
        try {
            for (int i = 0; i < 2; i++) blockers.add(db.submitRead(c -> {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new SQLException("test release timed out");
                return null;
            }));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var first = db.createReport(UUID.randomUUID(), "One", "queued-one", "minecraft:overworld", 0, 64, 0);
            var second = db.createReport(UUID.randomUUID(), "Two", "queued-two", "minecraft:overworld", 0, 64, 0);
            var rejected = db.submit(c -> 1);
            var failure = assertThrows(ExecutionException.class, () -> await(rejected));
            assertInstanceOf(RejectedExecutionException.class, failure.getCause());
            release.countDown();
            assertTimeoutPreemptively(Duration.ofSeconds(10), db::close);
            assertNotEquals(await(first), await(second));
            for (var blocker : blockers) await(blocker);
            assertThrows(ExecutionException.class, () -> await(db.submit(c -> 1)));
        } finally {
            release.countDown();
            db.close();
        }
        try (var reopened = open()) { assertEquals(2, count(reopened, "reports")); }
    }

    @Test
    void creatorApprovalsRequestsLiveAndPrefixPersistAcrossPooledReopen() throws Exception {
        UUID player = UUID.randomUUID();
        try (var db = open()) {
            var creators = new CreatorService(new SqlCreatorStore(db)); await(creators.load());
            await(creators.setPrefix(player, "Example", "<gradient:#FF0000:#0000FF>Creator</gradient>"));
            await(creators.requestLink(player, "Example", CreatorPlatform.TWITCH, "https://twitch.tv/old_creator"));
            await(creators.confirmLink(CreatorPlatform.TWITCH, "example"));
            await(creators.setLive(player, "Example", CreatorPlatform.TWITCH, true));
            var writes = new ArrayList<CompletableFuture<?>>();
            for (int i = 0; i < 10; i++) writes.add(creators.requestLink(player, "Example", CreatorPlatform.TWITCH,
                    "https://twitch.tv/creator_" + i));
            await(CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)));
            assertEquals("https://www.twitch.tv/old_creator", creators.profile(player).twitchUrl());
        }
        try (var db = open()) {
            var creators = new CreatorService(new SqlCreatorStore(db)); await(creators.load());
            assertEquals("https://www.twitch.tv/creator_9", await(creators.pending(CreatorPlatform.TWITCH)).getFirst().url());
            assertTrue(creators.profile(player).twitchLive());
            assertNotNull(creators.profile(player).customPrefix());
            var approved = await(creators.confirmLink(CreatorPlatform.TWITCH, "EXAMPLE"));
            assertEquals("https://www.twitch.tv/creator_9", approved.twitchUrl());
            assertTrue(await(creators.pending(CreatorPlatform.TWITCH)).isEmpty());
            await(creators.setPrefix(player, "Example", null));
            await(creators.setLive(player, "Example", CreatorPlatform.TWITCH, false));
        }
        try (var db = open()) {
            var profile = await(new SqlCreatorStore(db).loadProfiles()).get(player);
            assertNull(profile.customPrefix()); assertFalse(profile.twitchLive());
        }
    }

    private SqliteStore open() throws Exception { return open(options); }

    private SqliteStore open(DatabaseOptions config) throws Exception {
        var db = new SqliteStore(directory.resolve("unused.db"), config);
        try { await(db.initialize()); return db; }
        catch (Exception failure) { db.close(); throw failure; }
    }

    private Connection directConnection() throws Exception {
        Class.forName("com.mysql.cj.jdbc.Driver");
        Properties credentials = new Properties();
        credentials.setProperty("user", options.mysqlUsername());
        credentials.setProperty("password", options.mysqlPassword());
        credentials.setProperty("sslMode", options.mysqlSslMode());
        credentials.setProperty("connectTimeout", "2000");
        credentials.setProperty("socketTimeout", "5000");
        return DriverManager.getConnection("jdbc:mysql://" + options.mysqlHost() + ':' + options.mysqlPort()
                + '/' + options.mysqlDatabase(), credentials);
    }

    private static List<String> versions(SqliteStore db, String table) throws Exception {
        return await(db.submit(c -> {
            var versions = new ArrayList<String>();
            try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT version FROM " + table + " ORDER BY version")) {
                while (rows.next()) versions.add(rows.getString(1));
            }
            return versions;
        }));
    }

    private static Set<String> columns(SqliteStore db, String table) throws Exception {
        return await(db.submit(c -> {
            var names = new HashSet<String>();
            try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT * FROM " + table + " WHERE 1=0")) {
                var metadata = rows.getMetaData();
                for (int i = 1; i <= metadata.getColumnCount(); i++) names.add(metadata.getColumnName(i));
            }
            return names;
        }));
    }

    private static int count(SqliteStore db, String table) throws Exception {
        return await(db.submit(c -> {
            try (var statement = c.createStatement(); var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                rows.next(); return rows.getInt(1);
            }
        }));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing integration setting: " + name);
        return value;
    }

    private static <T> T await(CompletableFuture<T> result) throws Exception {
        return result.get(10, TimeUnit.SECONDS);
    }
}
