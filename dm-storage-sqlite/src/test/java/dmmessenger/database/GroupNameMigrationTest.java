package dmmessenger.database;

import dmmessenger.groups.GroupStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class GroupNameMigrationTest {
    @TempDir Path directory;
    @Test void upgradesExistingV010GroupsWithoutCascadingMembersOrReusingDeletedIds() throws Exception {
        Path file = directory.resolve("legacy.db");
        UUID owner = UUID.randomUUID(), member = UUID.randomUUID();
        String[] migrations = {"V001__initial.sql", "V002__groups.sql", "V003__custom_nickname.sql", "V004__messenger.sql",
                "V005__messenger_extended.sql", "V006__channel_voice.sql", "V007__group_appearance.sql", "V008__group_moderators.sql",
                "V009__report_participants.sql", "V010__channel_audience.sql"};
        Class.forName("org.sqlite.JDBC");
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file); var statement = connection.createStatement()) {
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY, applied_at INTEGER NOT NULL, checksum TEXT NOT NULL)");
            for (int i = 0; i < migrations.length; i++) {
                String sql;
                try (var input = SqliteStore.class.getResourceAsStream("/db/migrations/" + migrations[i])) {
                    assertNotNull(input); sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
                for (String part : sql.split(";")) if (!part.isBlank()) statement.execute(part);
                String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(sql.getBytes(StandardCharsets.UTF_8)));
                try (var insert = connection.prepareStatement("INSERT INTO schema_migrations VALUES(?,0,?)")) {
                    insert.setInt(1, i + 1); insert.setString(2, checksum); insert.executeUpdate();
                }
            }
            try (var insert = connection.prepareStatement("INSERT INTO chat_groups(id,name,name_lower,owner_uuid,owner_name,created_at,display_name,voice_enabled,chat_color) VALUES(7,'Old','old',?,'Owner',1,'<bold>Old</bold>',0,123)")) {
                insert.setString(1, owner.toString()); insert.executeUpdate();
            }
            try (var insert = connection.prepareStatement("INSERT INTO chat_group_members VALUES(7,?,'Member',1,1)")) {
                insert.setString(1, member.toString()); insert.executeUpdate();
            }
            statement.execute("UPDATE sqlite_sequence SET seq=77 WHERE name='chat_groups'");
        }
        try (var store = new SqliteStore(file, 5000, 64); var groups = new GroupStore(store)) {
            store.initialize().join();
            var old = groups.getGroupDetails(7).join();
            assertEquals("<bold>Old</bold>", old.name());
            assertFalse(old.voiceEnabled()); assertEquals(123, old.chatColor());
            assertEquals(member, old.members().getFirst().playerUuid());
            assertTrue(old.members().getFirst().moderator());
            var created = groups.createGroup(UUID.randomUUID(), "New", "x".repeat(24), "").join();
            assertTrue(created.ok()); assertEquals(78, created.details().id());
            assertTrue(store.submit(c -> { try (var s = c.createStatement(); var r = s.executeQuery("PRAGMA foreign_keys")) { return r.next() && r.getInt(1) == 1; } }).join());
            assertTrue(store.submit(c -> { try (var s = c.createStatement(); var r = s.executeQuery("PRAGMA foreign_key_check")) { return !r.next(); } }).join());
        }
    }
}
