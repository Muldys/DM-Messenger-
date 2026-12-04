package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dmmessenger.database.SqliteStore;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoiceSystemTest {
    @TempDir
    Path directory;

    @Test
    void voiceStorageEnforcesQuotaAndPathSafety() throws Exception {
        VoiceStorage storage = new VoiceStorage(directory, "voice");
        UUID owner = UUID.randomUUID();
        byte[] payload = new byte[1024];
        String relPath = storage.save(owner, payload, 10);
        assertEquals(1024, storage.load(relPath).length);
        assertThrows(SecurityException.class, () -> storage.load("../../etc/passwd"));
    }

    @Test
    void onlyDialogParticipantsCanAccessVoiceMetadata() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID eve = UUID.randomUUID();

        SqliteStore db = new SqliteStore(directory.resolve("dmmessenger.db"), 5000, 64);
        db.initialize().join();
        try (db) {
            MessengerStore ms = new MessengerStore(db);
            long voiceId = ms.saveVoiceNote(alice, "alice/test.dmv", 5000, 4096).join();
            ms.saveMessage(alice, "Alice", bob, "Bob", "Голосовое", voiceId, 5000, false).join();

            assertNotNull(ms.getAuthorizedVoiceNote(voiceId, alice).join());
            assertNotNull(ms.getAuthorizedVoiceNote(voiceId, bob).join());
            assertNull(ms.getAuthorizedVoiceNote(voiceId, eve).join());

            var history = ms.loadHistory(bob, alice, 0L, 10).join();
            assertEquals(1, history.size());
            assertEquals(5000, history.getFirst().voiceDurationMs());
        }
    }

    @Test
    void channelVoiceRequiresRecordedAudienceAndCurrentGroupMembership() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID eve = UUID.randomUUID();
        SqliteStore db = new SqliteStore(directory.resolve("channels.db"), 5000, 64);
        db.initialize().join();
        try (db) {
            MessengerStore messages = new MessengerStore(db);
            long localVoice = messages.saveVoiceNote(alice, "alice/local.dmv", 3000, 200).join();
            messages.saveChannelMessage("general", "general", "local", alice, "Alice",
                    "Voice message", localVoice, 3000, java.util.List.of(alice, bob)).join();
            assertNotNull(messages.getAuthorizedVoiceNote(localVoice, bob).join());
            assertNull(messages.getAuthorizedVoiceNote(localVoice, eve).join());
            assertEquals(localVoice, messages.loadChannelHistory(bob, "general", 0, 10)
                    .join().getFirst().voiceId());
            assertEquals("Голосовое сообщение", messages.loadChannelDialogSummary(bob, "general").join().lastPreview());
            assertTrue(messages.loadChannelHistory(eve, "general", 0, 10).join().isEmpty());

            dmmessenger.groups.GroupStore groups = new dmmessenger.groups.GroupStore(db);
            long groupId = groups.createGroup(alice, "Alice", "Team", "").join().details().id();
            groups.joinGroup(groupId, bob, "Bob", "").join();
            long groupVoice = messages.saveVoiceNote(alice, "alice/group.dmv", 3000, 200).join();
            messages.saveChannelMessage("group", String.valueOf(groupId), "group", alice, "Alice",
                    "Voice message", groupVoice, 3000, java.util.List.of(alice, bob)).join();
            assertNotNull(messages.getAuthorizedVoiceNote(groupVoice, bob).join());
            groups.leaveGroup(groupId, bob).join();
            assertNull(messages.getAuthorizedVoiceNote(groupVoice, bob).join());
        }
    }

    @Test
    void groupVoiceWriteRequiresCurrentSenderAndRecordsOnlyCurrentAudience() {
        UUID owner = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        UUID listener = UUID.randomUUID();
        SqliteStore db = new SqliteStore(directory.resolve("group-voice.db"), 5000, 64);
        db.initialize().join();
        try (db; var groups = new dmmessenger.groups.GroupStore(db)) {
            MessengerStore messages = new MessengerStore(db);
            long groupId = groups.createGroup(owner, "Owner", "Team", "").join().details().id();
            String key = Long.toString(groupId);
            assertTrue(groups.joinGroup(groupId, sender, "Sender", "").join().ok());
            assertTrue(groups.joinGroup(groupId, listener, "Listener", "").join().ok());
            long voice = messages.saveVoiceNote(sender, "sender/recording.dmv", 3000, 200).join();

            assertTrue(groups.kickMember(groupId, owner, listener).join().ok());
            var saved = messages.saveChannelVoice("group", key, "group", sender, "Sender", voice,
                    3000, List.of(owner, sender, listener)).join();
            assertEquals(List.of(owner, sender), saved.viewers());
            assertNotNull(messages.getAuthorizedVoiceNote(voice, owner).join());
            assertTrue(groups.joinGroup(groupId, listener, "Listener", "").join().ok());
            assertNull(messages.getAuthorizedVoiceNote(voice, listener).join());

            long pending = messages.saveVoiceNote(sender, "sender/pending.dmv", 3000, 200).join();
            assertTrue(groups.setVoiceEnabled(groupId, owner, false).join().ok());
            assertNull(messages.saveChannelVoice("group", key, "group", sender, "Sender", pending,
                    3000, List.of(owner, sender)).join());
            assertTrue(groups.setVoiceEnabled(groupId, owner, true).join().ok());
            assertTrue(groups.kickMember(groupId, owner, sender).join().ok());
            assertNull(messages.saveChannelVoice("group", key, "group", sender, "Sender", pending,
                    3000, List.of(owner, sender)).join());
            assertNull(messages.getAuthorizedVoiceNote(pending, owner).join());
        }
    }
}
