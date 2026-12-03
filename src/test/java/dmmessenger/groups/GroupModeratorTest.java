package dmmessenger.groups;

import dmmessenger.database.SqliteStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GroupModeratorTest {
    @TempDir Path directory;
    private final UUID owner = UUID.randomUUID();
    private final UUID mod = UUID.randomUUID();
    private final UUID otherMod = UUID.randomUUID();
    private final UUID member = UUID.randomUUID();

    private SqliteStore open() {
        var db = new SqliteStore(directory.resolve("roles.db"), 5000, 64);
        db.initialize().join();
        return db;
    }

    private long create(GroupStore groups) {
        long id = groups.createGroup(owner, "Owner", "Team", "").join().details().id();
        assertTrue(groups.joinGroup(id, mod, "Moderator", "").join().ok());
        assertTrue(groups.joinGroup(id, otherMod, "OtherMod", "").join().ok());
        assertTrue(groups.joinGroup(id, member, "Member", "").join().ok());
        assertTrue(groups.setModerator(id, owner, mod, true).join().ok());
        assertTrue(groups.setModerator(id, owner, otherMod, true).join().ok());
        return id;
    }

    @Test
    void moderatorManagesAppearanceAndOnlyKicksOrdinaryMembers() {
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = create(groups);
            assertTrue(groups.renameGroup(id, mod, "<bold>Renamed</bold>").join().ok());
            assertTrue(groups.setChatColor(id, mod, "#680CC3").join().ok());
            assertFalse(groups.kickMember(id, mod, owner).join().ok());
            assertFalse(groups.kickMember(id, mod, otherMod).join().ok());
            assertFalse(groups.kickMember(id, mod, mod).join().ok());
            assertTrue(groups.kickMember(id, mod, member).join().ok());
            assertEquals(3, groups.getGroupDetails(id).join().members().size());
        }
    }

    @Test
    void onlyOwnerControlsRolesAndOtherSensitiveSettings() {
        try (var db = open(); var groups = new GroupStore(db)) {
            long id = create(groups);
            assertFalse(groups.setModerator(id, mod, member, true).join().ok());
            assertFalse(groups.setModerator(id, member, member, true).join().ok());
            assertFalse(groups.setModerator(id, owner, owner, false).join().ok());
            assertFalse(groups.setModerator(id, owner, UUID.randomUUID(), true).join().ok());
            assertFalse(groups.setPassword(id, mod, "pw").join().ok());
            assertFalse(groups.setVoiceEnabled(id, mod, false).join().ok());
            assertFalse(groups.transferOwnership(id, mod, member).join().ok());
            assertFalse(groups.deleteGroup(id, mod).join().ok());
            assertFalse(groups.renameGroup(id, member, "Hijacked").join().ok());
            assertFalse(groups.kickMember(id, member, mod).join().ok());
            assertTrue(groups.kickMember(id, owner, otherMod).join().ok());
            assertTrue(groups.setModerator(id, owner, mod, false).join().ok());
            assertFalse(groups.setChatColor(id, mod, "#680CC3").join().ok());
        }
    }

    @Test
    void roleSurvivesRestartButNotLeavingAndRejoining() {
        long id;
        try (var db = open(); var groups = new GroupStore(db)) {
            id = create(groups);
        }
        try (var db = open(); var groups = new GroupStore(db)) {
            assertTrue(groups.getGroupDetails(id).join().canManage(mod));
            assertTrue(groups.leaveGroup(id, mod).join().ok());
            assertTrue(groups.joinGroup(id, mod, "Moderator", "").join().ok());
            assertFalse(groups.getGroupDetails(id).join().canManage(mod));
        }
    }

    @Test
    void administratorCanEnterPrivateGroupsPastLimitAndDeleteThem() {
        try (var db = open(); var groups = new GroupStore(db)) {
            UUID admin = UUID.randomUUID();
            for (int i = 0; i < GroupStore.MAX_GROUPS_PER_PLAYER; i++) {
                assertTrue(groups.createGroup(admin, "Admin", "Own" + i, "").join().ok());
            }
            long id = groups.createGroup(owner, "Owner", "Private", "secret").join().details().id();
            assertFalse(groups.joinGroup(id, admin, "Admin", "").join().ok());
            assertFalse(groups.joinGroup(id, member, "Member", "wrong").join().ok());
            assertTrue(groups.adminJoinGroup(id, admin, "Admin").join().ok());
            assertEquals(GroupStore.MAX_GROUPS_PER_PLAYER + 1, groups.listPlayerGroups(admin).join().size());
            assertFalse(groups.getGroupDetails(id).join().canManage(admin));
            assertFalse(groups.adminJoinGroup(id, admin, "Admin").join().ok());
            assertTrue(groups.adminDeleteGroup(id).join().ok());
            assertNull(groups.getGroupDetails(id).join());
        }
    }

    @Test
    void migrationKeepsAppearanceAndMembershipWithoutGrantingRoles() {
        long id;
        try (var db = open(); var groups = new GroupStore(db)) {
            id = create(groups);
            groups.setChatColor(id, owner, "#680CC3").join();
            db.submit(c -> {
                try (var statement = c.createStatement()) {
                    statement.execute("ALTER TABLE chat_group_members DROP COLUMN moderator");
                    statement.execute("DELETE FROM schema_migrations WHERE version=8");
                }
                return null;
            }).join();
        }
        try (var db = open(); var groups = new GroupStore(db)) {
            var details = groups.getGroupDetails(id).join();
            assertEquals(4, details.members().size());
            assertEquals(0x680CC3, details.chatColor());
            assertTrue(details.canManage(owner));
            assertFalse(details.canManage(mod));
        }
    }
}
