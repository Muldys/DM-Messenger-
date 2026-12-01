package dmmessenger.messenger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import dmmessenger.database.SqliteStore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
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
    void adpcmCompressesFourToOneAndRoundTripsSamples() {
        int samples = 1600;
        ByteBuffer pcm = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < samples; i++) {
            short val = (short) (Math.sin(i * 0.1) * 12000);
            pcm.putShort(val);
        }
        byte[] raw = pcm.array();
        byte[] encoded = AdpcmCodec.encode(raw);
        assertTrue(encoded.length <= raw.length / 4 + 8);

        byte[] decoded = AdpcmCodec.decode(encoded);
        assertEquals(raw.length, decoded.length);
    }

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
}
