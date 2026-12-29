package dmmessenger.groups;

import dmmessenger.config.PasswordPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dmmessenger.database.SqliteStore;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroupStoreTest {
    @TempDir
    Path directory;

    private SqliteStore open() {
        SqliteStore store = new SqliteStore(directory.resolve("dmmessenger.db"), 5000, 64);
        store.initialize().join();
        return store;
    }

    @Test void nativeGroupSettingsChangeNameAndPasswordTogetherAndPersistOneIdentity() {
        UUID owner = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        long id;
        try (var db = open(); var groups = new GroupStore(db)) {
            id = groups.createGroup(owner, "PVPlayer", "x".repeat(24), "first password").join().details().id();
            assertTrue(groups.joinGroup(id, first, "DMPlayer", "first password").join().ok());
            var result = groups.updateSettings(id, owner, "Shared voice", "second password").join();
            assertTrue(result.ok());
            assertEquals("Shared voice", result.details().name());
            assertTrue(result.details().hasPassword());
            assertFalse(groups.joinGroup(id, second, "SVCPlayer", "first password").join().ok());
            assertTrue(groups.joinGroup(id, second, "SVCPlayer", "second password").join().ok());
            assertEquals(id, groups.listPlayerGroups(first).join().getFirst().id());
        }
        try (var db = open(); var groups = new GroupStore(db)) {
            assertEquals("Shared voice", groups.getGroupDetails(id).join().name());
            assertEquals(3, groups.getGroupDetails(id).join().members().size());
            assertTrue(groups.updateSettings(id, owner, null, "").join().ok());
            assertFalse(groups.getGroupDetails(id).join().hasPassword());
            assertTrue(groups.joinGroup(id, UUID.randomUUID(), "NewPlayer", "").join().ok());
        }
    }

    @Test void invalidOrUnauthorizedCombinedSettingsCannotPartiallyRenameTheGroup() {
        UUID owner = UUID.randomUUID(), moderator = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = groups.createGroup(owner, "Owner", "Original", "original password").join().details().id();
            assertTrue(groups.joinGroup(id, moderator, "Moderator", "original password").join().ok());
            assertTrue(groups.setModerator(id, owner, moderator, true).join().ok());
            assertFalse(groups.updateSettings(id, owner, "InvalidPartial", "x".repeat(129)).join().ok());
            assertFalse(groups.updateSettings(id, moderator, "ForbiddenPartial", "new password").join().ok());
            assertEquals("Original", groups.getGroupDetails(id).join().name());
            assertTrue(groups.joinGroup(id, UUID.randomUUID(), "Outsider", "original password").join().ok());
            assertTrue(groups.updateSettings(id, moderator, "Renamed", null).join().ok());
            assertTrue(groups.getGroupDetails(id).join().hasPassword());
        }
    }

    @Test
    void enforcesNameLengthUniquenessAndFiveGroupLimit() {
        UUID owner = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            assertFalse(groups.createGroup(owner, "Owner", "", "").join().ok());
            assertFalse(groups.createGroup(owner, "Owner", "x".repeat(25), "").join().ok());

            assertTrue(groups.createGroup(owner, "Owner", "TeamAlpha", "").join().ok());
            assertFalse(groups.createGroup(owner, "Owner", "teamalpha", "").join().ok());

            for (int i = 2; i <= 5; i++) {
                assertTrue(groups.createGroup(owner, "Owner", "Group" + i, "").join().ok());
            }
            // 6th group must be rejected
            assertFalse(groups.createGroup(owner, "Owner", "Group6", "").join().ok());
            assertEquals(5, groups.listPlayerGroups(owner).join().size());
        }
    }

    @Test
    void passwordProtectionAndOwnerControlsPersistAcrossRestart() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        long groupId;

        try (var db = open(); var groups = new GroupStore(db)) {
            var created = groups.createGroup(owner, "Owner", "SecretClub", "pass123").join();
            assertTrue(created.ok());
            groupId = created.details().id();
            assertTrue(created.details().hasPassword());
            assertTrue(created.details().voiceEnabled());

            assertFalse(groups.joinGroup(groupId, member, "Member", "wrong").join().ok());
            assertTrue(groups.joinGroup(groupId, member, "Member", "pass123").join().ok());

            // Non-owner cannot rename or delete
            assertFalse(groups.renameGroup(groupId, member, "Hacked").join().ok());
            assertFalse(groups.deleteGroup(groupId, member).join().ok());
            assertFalse(groups.setVoiceEnabled(groupId, member, false).join().ok());
            assertTrue(groups.setVoiceEnabled(groupId, owner, false).join().ok());

            // Owner renames and removes password
            assertTrue(groups.renameGroup(groupId, owner, "OpenClub").join().ok());
            assertTrue(groups.setPassword(groupId, owner, "").join().ok());
        }

        try (var reopened = open(); var groups = new GroupStore(reopened)) {
            var details = groups.getGroupDetails(groupId).join();
            assertNotNull(details);
            assertEquals("OpenClub", details.name());
            assertFalse(details.hasPassword());
            assertFalse(details.voiceEnabled());
            assertEquals(2, details.members().size());

            // Transfer ownership, then original owner can leave; new owner can delete
            assertTrue(groups.transferOwnership(groupId, owner, member).join().ok());
            assertTrue(groups.leaveGroup(groupId, owner).join().ok());
            assertEquals(1, groups.getGroupDetails(groupId).join().members().size());

            assertTrue(groups.deleteGroup(groupId, member).join().ok());
            assertNull(groups.getGroupDetails(groupId).join());
        }
    }

    @Test
    void legacyPasswordRequiresOwnerResetAndDoesNotOpenTheGroup() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = groups.createGroup(owner, "Owner", "Legacy", "").join().details().id();
            db.submit(c -> {
                try (var update = c.prepareStatement("UPDATE chat_groups SET password_hash = ? WHERE id = ?")) {
                    update.setString(1, "000102030405060708090a0b0c0d0e0f:eb581f1a9a2011d2e99168e5483fc2c14c71a6df712c9403c6f8d0a21bed3a17");
                    update.setLong(2, id);
                    update.executeUpdate();
                }
                return null;
            }).join();

            assertTrue(groups.getGroupDetails(id).join().hasPassword());
            assertFalse(groups.joinGroup(id, member, "Member", "").join().ok());
            var legacyJoin = groups.joinGroup(id, member, "Member", "pw").join();
            assertFalse(legacyJoin.ok());
            assertTrue(legacyJoin.message().contains("задать пароль заново"));
            assertFalse(groups.setPassword(id, member, "new").join().ok());
            assertTrue(groups.setPassword(id, owner, "new").join().ok());
            assertFalse(groups.joinGroup(id, member, "Member", "pw").join().ok());
            assertTrue(groups.joinGroup(id, member, "Member", "new").join().ok());
        }
    }

    @Test
    void rejectsInvalidPasswordsBeforeCreatingJoiningOrUpdatingGroups() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = groups.createGroup(owner, "Owner", "Open", null).join().details().id();
            for (String invalid : List.of("x".repeat(129), "starts\nends", "\uD800")) {
                assertFalse(groups.createGroup(owner, "Owner", "Invalid", invalid).join().ok());
                assertFalse(groups.joinGroup(id, member, "Member", invalid).join().ok());
                assertFalse(groups.setPassword(id, owner, invalid).join().ok());
            }
            var details = groups.getGroupDetails(id).join();
            assertFalse(details.hasPassword());
            assertEquals(1, details.members().size());
            assertEquals(1, groups.listPlayerGroups(owner).join().size());
        }
    }

    @Test
    void passwordPolicyReloadUsesNewLimitsAndKeepsExistingHashesVerifiable() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = groups.createGroup(owner, "Owner", "Locked", "pw").join().details().id();

            groups.configurePasswords(new PasswordPolicy(100_000, 2, 2));
            assertFalse(groups.createGroup(owner, "Owner", "TooLong", "abc").join().ok());
            var rejectedJoin = groups.joinGroup(id, member, "Member", "abc").join();
            assertFalse(rejectedJoin.ok());
            assertTrue(rejectedJoin.message().contains("не более 2"));
            assertFalse(groups.setPassword(id, owner, "abc").join().ok());
            assertTrue(groups.joinGroup(id, member, "Member", "pw").join().ok());
            assertTrue(groups.setPassword(id, owner, "ok").join().ok());

            String storedHash = db.submit(c -> {
                try (var query = c.prepareStatement("SELECT password_hash FROM chat_groups WHERE id = ?")) {
                    query.setLong(1, id);
                    try (var rows = query.executeQuery()) {
                        assertTrue(rows.next());
                        return rows.getString(1);
                    }
                }
            }).join();
            assertTrue(storedHash.startsWith("pbkdf2-sha256$v1$100000$"));
            assertTrue(PasswordHasher.verify("ok", storedHash));
        }
    }

    @Test
    void rejectsJoinWhenPasswordChangesDuringVerification() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        var passwords = new GroupPasswordService();
        try (var db = open(); var groups = new GroupStore(db, passwords)) {
            long id = groups.createGroup(owner, "Owner", "Locked", "old").join().details().id();
            passwords.submit(() -> {
                workerStarted.countDown();
                try {
                    releaseWorker.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                return true;
            });
            try {
                assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
                var join = groups.joinGroup(id, member, "Member", "old");
                assertTrue(groups.setPassword(id, owner, "").get(5, TimeUnit.SECONDS).ok());
                assertFalse(join.isDone());
                releaseWorker.countDown();
                assertFalse(join.get(5, TimeUnit.SECONDS).ok());
                assertEquals(1, groups.getGroupDetails(id).join().members().size());
            } finally {
                releaseWorker.countDown();
            }
        }
    }

    @Test
    void saturatedPasswordQueueRejectsNewWorkAndFinishesPendingRequestsOnClose() throws Exception {
        UUID owner = UUID.randomUUID();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        var passwords = new GroupPasswordService();
        try (var db = open(); var groups = new GroupStore(db, passwords)) {
            var running = passwords.submit(() -> {
                workerStarted.countDown();
                try {
                    releaseWorker.await();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                }
                return true;
            });
            try {
                assertTrue(workerStarted.await(5, TimeUnit.SECONDS));
                var pending = new ArrayList<CompletableFuture<Optional<Boolean>>>();
                for (int i = 0; i < PasswordPolicy.DEFAULTS.queueCapacity(); i++) {
                    pending.add(passwords.submit(() -> true));
                }
                var result = groups.createGroup(owner, "Owner", "Locked", "pw").get(5, TimeUnit.SECONDS);
                assertFalse(result.ok());
                assertTrue(result.message().contains("занята"));
                assertTrue(groups.listPlayerGroups(owner).get(5, TimeUnit.SECONDS).isEmpty());

                groups.close();
                assertTrue(running.get(5, TimeUnit.SECONDS).isEmpty());
                for (var operation : pending) {
                    assertTrue(operation.get(5, TimeUnit.SECONDS).isEmpty());
                }
            } finally {
                releaseWorker.countDown();
            }
        }
    }

    @Test
    void ownerCanKickMember() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = groups.createGroup(owner, "Owner", "Squad", "").join().details().id();
            assertTrue(groups.joinGroup(id, member, "Member", "").join().ok());
            assertTrue(groups.kickMember(id, owner, member).join().ok());
            assertEquals(1, groups.getGroupDetails(id).join().members().size());
        }
    }

    @Test
    void formattedNamesUseVisibleLengthSearchAndUniqueness() {
        UUID owner = UUID.randomUUID();
        String decorated = "<gradient:#680CC3:#D200FF>Дисонька</gradient>";
        try (var db = open(); var groups = new GroupStore(db)) {
            var created = groups.createGroup(owner, "Owner", decorated, "").join();
            assertTrue(created.ok());
            assertEquals(decorated, created.details().name());
            assertEquals(GroupNames.DEFAULT_COLOR, created.details().chatColor());
            assertEquals(1, groups.searchGroups(owner, "дисон", 10).join().size());
            assertFalse(groups.createGroup(owner, "Owner", "ДИСОНЬКА", "").join().ok());
            assertFalse(groups.createGroup(owner, "Owner", "<red></red>", "").join().ok());
            assertFalse(groups.createGroup(owner, "Owner", "<bold>" + "x".repeat(25) + "</bold>", "").join().ok());
            assertFalse(groups.createGroup(owner, "Owner", "<red>".repeat(110) + "x", "").join().ok());
            assertTrue(groups.renameGroup(created.details().id(), owner, "<bold>" + "я".repeat(16) + "</bold>").join().ok());
        }
    }

    @Test
    void groupColorIsOwnerControlledAndPersists() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        long id;
        try (var db = open(); var groups = new GroupStore(db)) {
            id = groups.createGroup(owner, "Owner", "Colors", "").join().details().id();
            assertTrue(groups.joinGroup(id, member, "Member", "").join().ok());
            assertFalse(groups.setChatColor(id, member, "#680CC3").join().ok());
            assertFalse(groups.setChatColor(id, owner, "#XYZ123").join().ok());
            assertTrue(groups.setChatColor(id, owner, "#680CC3").join().ok());
            assertEquals(0x680CC3, groups.listPlayerGroups(member).join().getFirst().chatColor());
        }
        try (var reopened = open(); var groups = new GroupStore(reopened)) {
            assertEquals(0x680CC3, groups.getGroupDetails(id).join().chatColor());
        }
    }

    @Test
    void appearanceMigrationPreservesExistingGroupAndMembers() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        long id;
        try (var db = open(); var groups = new GroupStore(db)) {
            id = groups.createGroup(owner, "Owner", "Existing", "pw").join().details().id();
            assertTrue(groups.joinGroup(id, member, "Member", "pw").join().ok());
            db.submit(c -> {
                try (var statement = c.createStatement()) {
                    statement.execute("ALTER TABLE chat_groups DROP COLUMN display_name");
                    statement.execute("ALTER TABLE chat_groups DROP COLUMN chat_color");
                    statement.execute("ALTER TABLE chat_group_members DROP COLUMN moderator");
                    statement.execute("DELETE FROM schema_migrations WHERE version IN (7, 8)");
                }
                return null;
            }).join();
        }
        try (var reopened = open(); var groups = new GroupStore(reopened)) {
            var migrated = groups.getGroupDetails(id).join();
            assertEquals("Existing", migrated.name());
            assertEquals(2, migrated.members().size());
            assertTrue(migrated.hasPassword());
            assertEquals(GroupNames.DEFAULT_COLOR, migrated.chatColor());
        }
    }
}
