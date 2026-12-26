package dmmessenger.messenger;

import dmmessenger.database.SqliteStore;
import dmmessenger.groups.GroupStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessengerStoreTest {
    @TempDir
    Path directory;

    private SqliteStore open() {
        SqliteStore store = new SqliteStore(directory.resolve("dmmessenger.db"), 5000, 64);
        store.initialize().join();
        return store;
    }

    @Test
    void channelHistoryAndSummaryRequireBothRecordedAudienceAndCurrentSubtype() {
        UUID author = UUID.randomUUID(), viewer = UUID.randomUUID(), outsider = UUID.randomUUID();
        try (var db = open()) {
            var messages = new MessengerStore(db);
            var legacy = messages.saveChannelMessage("general", "general", "global", author, "Alice", "old global", null).join();
            var limited = messages.saveChannelMessage("general", "general", "global", author, "Alice", "limited global", List.of(viewer)).join();
            var staff = messages.saveChannelMessage("general", "general", "staff", author, "Alice", "staff chat", List.of(viewer)).join();
            messages.saveChannelMessage("general", "general", "global", author, "Alice", "nobody", List.of()).join();

            assertEquals(List.of(legacy), messages.loadChannelHistory(outsider, "general", 0, 10).join());
            assertEquals(List.of(legacy, limited, staff), messages.loadChannelHistory(viewer, "general", 0, 10).join());
            assertEquals(List.of(legacy, limited), messages.loadChannelHistory(viewer, "general", 0, 10, Set.of("global")).join());
            assertEquals(List.of(legacy), messages.loadChannelHistory(viewer, "general", limited.id(), 10, Set.of("global")).join());
            assertTrue(messages.loadChannelHistory(viewer, "general", 0, 10, Set.of()).join().isEmpty());

            var filtered = messages.loadChannelDialogSummary(viewer, "general", Set.of("global")).join();
            assertEquals("[Г] Alice: limited global", filtered.lastPreview());
            assertEquals(2, filtered.unreadCount());
            var outsiders = messages.loadChannelDialogSummary(outsider, "general").join();
            assertEquals("[Г] Alice: old global", outsiders.lastPreview());
            assertEquals(1, outsiders.unreadCount());
            var blocked = messages.loadChannelDialogSummary(viewer, "general", Set.of()).join();
            assertEquals("", blocked.lastPreview());
            assertEquals(0, blocked.lastMessageAt());
            assertEquals(0, blocked.unreadCount());
        }
    }

    @Test
    void channelStateActionsOnlyAffectMessagesAllowedToViewer() {
        UUID author = UUID.randomUUID(), recipient = UUID.randomUUID(), outsider = UUID.randomUUID();
        try (var db = open()) {
            var messages = new MessengerStore(db);
            messages.clearOrDeleteDialog(recipient, "general", true).join();
            messages.clearOrDeleteDialog(outsider, "general", true).join();
            var direct = messages.saveChannelMessage("general", "general", "global", author, "Alice", "first", List.of(recipient)).join();
            var staff = messages.saveChannelMessage("general", "general", "staff", author, "Alice", "second", List.of(recipient)).join();
            messages.markChannelRead(recipient, "general", Set.of("global")).join();

            assertFalse(messages.loadChannelDialogSummary(recipient, "general").join().hidden());
            assertEquals(1, messages.loadChannelDialogSummary(recipient, "general").join().unreadCount());
            assertTrue(messages.loadChannelDialogSummary(outsider, "general").join().hidden());
            messages.hideMessageForMe(outsider, "general", direct.id()).join();
            messages.hideMessageForMe(recipient, "general", staff.id(), Set.of("global")).join();
            assertEquals(List.of(direct, staff), messages.loadChannelHistory(recipient, "general", 0, 10).join());
            assertEquals(0, db.submit(c -> {
                try (var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM messenger_hidden_messages")) {
                    rs.next(); return rs.getInt(1);
                }
            }).join());

            messages.clearOrDeleteDialog(recipient, "general", false, Set.of("global")).join();
            assertEquals(List.of(staff), messages.loadChannelHistory(recipient, "general", 0, 10).join());
            messages.hideMessageForMe(recipient, "general", staff.id()).join();
            assertTrue(messages.loadChannelHistory(recipient, "general", 0, 10).join().isEmpty());
        }
    }

    @Test
    void privateStateRequiresAnExistingConversationAndVisibleMessage() {
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(), carol = UUID.randomUUID();
        String bobDialog = bob.toString();
        try (var db = open()) {
            var messages = new MessengerStore(db);
            var first = messages.saveMessage(alice, "Alice", bob, "Bob", "first", null, false).join();
            var reply = messages.saveMessage(bob, "Bob", alice, "Alice", "reply", null, false).join();
            messages.saveMessage(bob, "Bob", carol, "Carol", "separate", null, false).join();

            messages.hideMessageForMe(alice, bobDialog, Long.MAX_VALUE).join();
            messages.hideMessageForMe(alice, carol.toString(), first.id()).join();
            messages.hideMessageForMe(carol, bobDialog, first.id()).join();
            messages.clearOrDeleteDialog(alice, carol.toString(), true).join();
            messages.clearOrDeleteDialog(carol, alice.toString(), false).join();
            messages.clearOrDeleteDialog(alice, "invalid dialog", true).join();
            assertStateRows(db, 0, 0);

            messages.hideMessageForMe(alice, bobDialog, first.id()).join();
            assertEquals(List.of(reply), messages.loadHistory(alice, bob, 0, 10).join());
            assertEquals(List.of(first, reply), messages.loadHistory(bob, alice, 0, 10).join());
            messages.clearOrDeleteDialog(alice, bobDialog, false).join();
            messages.hideMessageForMe(alice, bobDialog, reply.id()).join();
            assertTrue(messages.loadHistory(alice, bob, 0, 10).join().isEmpty());
            assertEquals(1, messages.markDialogRead(bob, alice).join());
            assertStateRows(db, 1, 1);
        }
    }

    @Test
    void channelStateRequiresACanonicalDialogAndCurrentAccess() {
        UUID owner = UUID.randomUUID(), formerMember = UUID.randomUUID();
        try (var db = open(); var groups = new GroupStore(db)) {
            var messages = new MessengerStore(db);
            var group = groups.createGroup(owner, "Owner", "Test Group", "").join().details();
            String key = Long.toString(group.id());
            String dialog = "group:" + key;
            assertTrue(groups.joinGroup(group.id(), formerMember, "Member", "").join().ok());

            messages.markChannelRead(owner, dialog).join();
            messages.clearOrDeleteDialog(owner, dialog, false).join();
            assertStateRows(db, 0, 0);

            var message = messages.saveChannelMessage("group", key, "group", owner, "Owner", "hello", List.of(owner, formerMember)).join();
            assertTrue(groups.kickMember(group.id(), owner, formerMember).join().ok());
            messages.markChannelRead(formerMember, dialog).join();
            messages.hideMessageForMe(formerMember, dialog, message.id()).join();
            messages.clearOrDeleteDialog(formerMember, dialog, true).join();
            messages.clearOrDeleteDialog(owner, "group:0" + key, true).join();
            messages.markChannelRead(owner, "group:" + Long.MAX_VALUE).join();
            messages.markChannelRead(owner, "group:invalid").join();
            messages.clearOrDeleteDialog(owner, "admin", true, Set.of("global")).join();
            assertStateRows(db, 0, 0);

            messages.markChannelRead(owner, dialog).join();
            assertEquals(0, messages.loadChannelDialogSummary(owner, dialog).join().unreadCount());
            messages.clearOrDeleteDialog(owner, dialog, true).join();
            assertTrue(messages.loadChannelDialogSummary(owner, dialog).join().hidden());
            assertTrue(messages.loadChannelHistory(owner, dialog, 0, 10).join().isEmpty());
            assertStateRows(db, 0, 1);
        }
    }

    private static void assertStateRows(SqliteStore db, int hiddenMessages, int dialogs) {
        var counts = db.submit(c -> {
            try (var statement = c.createStatement(); var rows = statement.executeQuery(
                    "SELECT (SELECT COUNT(*) FROM messenger_hidden_messages), (SELECT COUNT(*) FROM messenger_dialog_state)")) {
                rows.next();
                return List.of(rows.getInt(1), rows.getInt(2));
            }
        }).join();
        assertEquals(List.of(hiddenMessages, dialogs), counts);
    }

    @Test
    void globalVoiceWithoutReceiptDoesNotAppearInPreviewOrUnreadCount() {
        UUID author = UUID.randomUUID(), recipient = UUID.randomUUID(), outsider = UUID.randomUUID();
        try (var db = open()) {
            var messages = new MessengerStore(db);
            long voice = messages.saveVoiceNote(author, "voice.dmv", 2000, 100).join();
            messages.saveChannelVoice("general", "general", "global", author, "Alice", voice, 2000, List.of(recipient)).join();
            assertTrue(messages.loadChannelHistory(outsider, "general", 0, 10).join().isEmpty());
            assertEquals("", messages.loadChannelDialogSummary(outsider, "general").join().lastPreview());
            assertEquals(0, messages.loadChannelDialogSummary(outsider, "general").join().unreadCount());
            assertEquals("Голосовое сообщение", messages.loadChannelDialogSummary(recipient, "general").join().lastPreview());
            assertEquals(1, messages.loadChannelDialogSummary(recipient, "general").join().unreadCount());
        }
    }

    @Test
    void migrationPreservesLegacyGlobalAndLocalVisibility() throws Exception {
        try (var ignored = open()) { }
        Path legacy = directory.resolve("legacy.db");
        try (var files = Files.list(directory)) {
            Path backup = files.filter(path -> path.getFileName().toString().startsWith("dmmessenger.db.before-v010-"))
                    .findFirst().orElseThrow();
            Files.copy(backup, legacy);
        }

        UUID author = UUID.randomUUID(), viewer = UUID.randomUUID(), outsider = UUID.randomUUID();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + legacy);
             var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO channel_messages(channel_type, channel_key, sub_type, sender_uuid, sender_name, body, created_at)
                    VALUES ('general', 'general', 'global', '%1$s', 'Alice', 'old global', 10),
                           ('general', 'general', 'local', '%1$s', 'Alice', 'old local', 20)
                    """.formatted(author));
            statement.executeUpdate("INSERT INTO channel_message_visibility(message_id, viewer_uuid) VALUES(2, '" + viewer + "')");
        }
        try (var db = new SqliteStore(legacy, 5000, 64)) {
            db.initialize().join();
            var messages = new MessengerStore(db);
            assertEquals(List.of("old global", "old local"), messages.loadChannelHistory(viewer, "general", 0, 10)
                    .join().stream().map(MessengerRepository.ChannelMessage::body).toList());
            assertEquals(List.of("old global"), messages.loadChannelHistory(outsider, "general", 0, 10)
                    .join().stream().map(MessengerRepository.ChannelMessage::body).toList());
        }
    }

    @Test
    void joinedIdentityRepairsLabelsWithoutChangingMessageRecipientOrPrivateSettings() {
        UUID sender = UUID.randomUUID(), receiver = UUID.randomUUID();
        try (var db = open()) {
            MessengerStore messages = new MessengerStore(db);
            String prefix = receiver.toString().substring(0, 8);
            messages.saveMessage(sender, "Alice", receiver, prefix, "original", null, false).join();
            messages.setPmEnabled(receiver, prefix, false).join();
            messages.rememberPlayer(receiver, "Muldys").join();
            assertEquals(receiver, messages.findKnownPlayer("muldys").join().uuid());
            assertEquals("Muldys", messages.findKnownPlayer(receiver).join().name());
            assertNull(messages.findKnownPlayer(prefix).join());
            assertEquals("Muldys", messages.loadDialogs(sender, 10).join().getFirst().peerName());
            assertFalse(messages.loadPmSettings().join().get(receiver));
            var history = messages.loadHistory(receiver, sender, 0, 10).join();
            assertEquals(1, history.size());
            assertEquals(receiver, history.getFirst().receiverUuid());
            assertEquals("original", history.getFirst().body());
        }
    }

    @Test
    void messagesPersistAcrossRestartWithPaginationAndReadReceipts() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        try (var db = open()) {
            MessengerStore ms = new MessengerStore(db);
            ms.saveMessage(alice, "Alice", bob, "Bob", "Привет 1", null, false).join();
            ms.saveMessage(alice, "Alice", bob, "Bob", "Привет 2", null, false).join();
            ms.saveMessage(bob, "Bob", alice, "Alice", "Ответ 3", null, false).join();
            ms.setPmEnabled(bob, "Bob", false).join();
        }

        try (var reopened = open()) {
            MessengerStore ms = new MessengerStore(reopened);
            assertFalse(ms.loadPmSettings().join().get(bob));

            var bobDialogs = ms.loadDialogs(bob, 10).join();
            assertEquals(1, bobDialogs.size());
            assertEquals(2, bobDialogs.getFirst().unreadCount());

            var latestPage = ms.loadHistory(bob, alice, 0L, 2).join();
            assertEquals(2, latestPage.size());
            assertEquals("Привет 2", latestPage.get(0).body());
            assertEquals("Ответ 3", latestPage.get(1).body());

            var olderPage = ms.loadHistory(bob, alice, latestPage.getFirst().id(), 2).join();
            assertEquals(1, olderPage.size());
            assertEquals("Привет 1", olderPage.getFirst().body());

            int marked = ms.markDialogRead(bob, alice).join();
            assertEquals(2, marked);
            assertEquals(0, ms.countTotalUnread(bob).join());

            var afterRead = ms.loadHistory(alice, bob, 0L, 10).join();
            assertNotNull(afterRead.get(0).readAt());
            assertNull(afterRead.get(2).readAt());
        }
    }

    @Test
    void searchesKnownOfflinePlayers() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        try (var db = open()) {
            MessengerStore ms = new MessengerStore(db);
            ms.saveMessage(alice, "Alice", bob, "BuilderBob", "hi", null, false).join();
            var found = ms.searchKnownPlayers("builder", alice, 10).join();
            assertEquals(1, found.size());
            assertEquals("BuilderBob", found.getFirst().name());
            assertTrue(ms.searchKnownPlayers("builder", bob, 10).join().isEmpty());
            assertEquals(found.getFirst(), ms.findKnownPlayer("builderbob").join());
            assertNull(ms.findKnownPlayer("builder").join());
        }
    }
}
