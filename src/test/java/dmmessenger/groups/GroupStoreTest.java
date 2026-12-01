package dmmessenger.groups;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dmmessenger.database.SqliteStore;

import java.nio.file.Path;
import java.util.UUID;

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

    @Test
    void enforcesNameLengthUniquenessAndFiveGroupLimit() {
        UUID owner = UUID.randomUUID();
        try (var db = open()) {
            GroupStore groups = new GroupStore(db);

            assertFalse(groups.createGroup(owner, "Owner", "", "").join().ok());
            assertFalse(groups.createGroup(owner, "Owner", "ОченьДлинноеНазвание", "").join().ok());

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

        try (var db = open()) {
            GroupStore groups = new GroupStore(db);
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

        try (var reopened = open()) {
            GroupStore groups = new GroupStore(reopened);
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
    void ownerCanKickMember() {
        UUID owner = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        try (var db = open()) {
            GroupStore groups = new GroupStore(db);
            long id = groups.createGroup(owner, "Owner", "Squad", "").join().details().id();
            assertTrue(groups.joinGroup(id, member, "Member", "").join().ok());
            assertTrue(groups.kickMember(id, owner, member).join().ok());
            assertEquals(1, groups.getGroupDetails(id).join().members().size());
        }
    }
}
