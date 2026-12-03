package dmmessenger.messenger;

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

class MessengerStoreTest {
    @TempDir
    Path directory;

    private SqliteStore open() {
        SqliteStore store = new SqliteStore(directory.resolve("dmmessenger.db"), 5000, 64);
        store.initialize().join();
        return store;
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
