package dmmessenger.creators;

import dmmessenger.database.SqliteStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SqlCreatorStoreTest {
    @TempDir Path directory;
    private SqliteStore open() {
        var db = new SqliteStore(directory.resolve("creators.db"), 5000, 64);
        db.initialize().join(); return db;
    }

    @Test void prefixApprovedChannelsLiveFlagsAndLatestPendingSurviveReopenAndReset() {
        UUID player = UUID.randomUUID();
        try (var db = open()) {
            var service = new CreatorService(new SqlCreatorStore(db)); service.load().join();
            service.setPrefix(player, "Example", "<gradient:#680CC3:#D200FF>[VIP]</gradient>").join();
            service.requestLink(player, "Example", CreatorPlatform.TWITCH, "https://twitch.tv/old_channel").join();
            service.confirmLink(CreatorPlatform.TWITCH, "eXaMpLe").join();
            service.setLive(player, "Example", CreatorPlatform.TWITCH, true).join();
            service.requestLink(player, "Example", CreatorPlatform.TWITCH, "https://twitch.tv/new_channel").join();
            service.requestLink(player, "Example", CreatorPlatform.TWITCH, "https://twitch.tv/latest_channel").join();
            service.requestLink(player, "Example", CreatorPlatform.YOUTUBE, "https://youtube.com/@Example").join();
            assertEquals("https://www.twitch.tv/old_channel", service.profile(player).twitchUrl());
            assertTrue(service.profile(player).twitchLive());
            assertEquals(1, service.pending(CreatorPlatform.TWITCH).join().size());
        }
        try (var db = open()) {
            var service = new CreatorService(new SqlCreatorStore(db)); service.load().join();
            assertEquals("<gradient:#680CC3:#D200FF>[VIP]</gradient>", service.profile(player).customPrefix());
            assertEquals("https://www.twitch.tv/latest_channel", service.pending(CreatorPlatform.TWITCH).join().getFirst().url());
            assertEquals(1, service.pending(CreatorPlatform.YOUTUBE).join().size());
            var confirmed = service.confirmLink(CreatorPlatform.TWITCH, "Example").join();
            assertEquals("https://www.twitch.tv/latest_channel", confirmed.twitchUrl());
            assertTrue(confirmed.twitchLive());
            assertTrue(service.pending(CreatorPlatform.TWITCH).join().isEmpty());
            assertEquals(1, service.pending(CreatorPlatform.YOUTUBE).join().size(), "confirming Twitch does not approve or remove YouTube");
            service.setPrefix(player, "Example", null).join();
        }
        try (var db = open()) {
            assertNull(new SqlCreatorStore(db).loadProfiles().join().get(player).customPrefix());
        }
    }

    @Test void confirmationIsAtomicAndConcurrentAdminsCannotApproveOneRequestTwice() {
        UUID player = UUID.randomUUID();
        try (var db = open()) {
            var repository = new SqlCreatorStore(db);
            repository.requestLink(player, "Example", CreatorPlatform.YOUTUBE, "https://youtube.com/@Example").join();
            var first = repository.confirmLink(CreatorPlatform.YOUTUBE, "Example").handle((profile, error) -> error == null);
            var second = repository.confirmLink(CreatorPlatform.YOUTUBE, "Example").handle((profile, error) -> error == null);
            assertEquals(1, (first.join() ? 1 : 0) + (second.join() ? 1 : 0));
            assertTrue(repository.pending(CreatorPlatform.YOUTUBE).join().isEmpty());

            repository.requestLink(player, "Example", CreatorPlatform.YOUTUBE, "https://youtube.com/@NewExample").join();
            db.submit(c -> { try (var s = c.createStatement()) {
                s.execute("CREATE TRIGGER creator_approval_failure BEFORE DELETE ON creator_link_requests BEGIN SELECT RAISE(FAIL,'fixture failure'); END");
            } return null; }).join();
            assertThrows(CompletionException.class, () -> repository.confirmLink(CreatorPlatform.YOUTUBE, "Example").join());
            assertEquals("https://www.youtube.com/@Example", repository.loadProfiles().join().get(player).youtubeUrl());
            assertEquals("https://www.youtube.com/@NewExample", repository.pending(CreatorPlatform.YOUTUBE).join().getFirst().url());
        }
    }

    @Test void cacheNeverPublishesFailedWritesAndLiveRequiresApprovalOfTheSamePlatform() {
        UUID player = UUID.randomUUID();
        var db = open();
        var service = new CreatorService(new SqlCreatorStore(db)); service.load().join();
        try {
            service.setPrefix(player, "Example", "Original").join();
            service.requestLink(player, "Example", CreatorPlatform.TWITCH, "https://twitch.tv/example").join();
            var failure = assertThrows(CompletionException.class, () -> service.setLive(player, "Example", CreatorPlatform.TWITCH, true).join());
            assertEquals(CreatorException.Code.NO_APPROVED_CHANNEL, ((CreatorException) failure.getCause()).code());
            service.confirmLink(CreatorPlatform.TWITCH, "Example").join();
            assertThrows(CompletionException.class, () -> service.setLive(player, "Example", CreatorPlatform.YOUTUBE, true).join());
            service.setLive(player, "Example", CreatorPlatform.TWITCH, true).join();
            assertEquals("Original", service.profile(player).customPrefix());
        } finally { db.close(); }
        assertThrows(CompletionException.class, () -> service.setPrefix(player, "Example", "Unsaved").join());
        assertEquals("Original", service.profile(player).customPrefix());
    }

    @Test void serializedRequestReplacementHasOneLatestRequestAndAmbiguousNamesCannotApproveWrongUuid() {
        UUID player = UUID.randomUUID();
        try (var db = open()) {
            var service = new CreatorService(new SqlCreatorStore(db)); service.load().join();
            var writes = new ArrayList<CompletableFuture<?>>();
            for (int i = 0; i < 20; i++) writes.add(service.requestLink(player, "Example", CreatorPlatform.TWITCH, "https://twitch.tv/channel_" + i));
            CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new)).join();
            var pending = service.pending(CreatorPlatform.TWITCH).join();
            assertEquals(1, pending.size());
            assertEquals("https://www.twitch.tv/channel_19", pending.getFirst().url());
            service.requestLink(UUID.randomUUID(), "EXAMPLE", CreatorPlatform.TWITCH, "https://twitch.tv/someone_else").join();
            var failure = assertThrows(CompletionException.class, () -> service.confirmLink(CreatorPlatform.TWITCH, "Example").join());
            assertEquals(CreatorException.Code.AMBIGUOUS_REQUEST, ((CreatorException) failure.getCause()).code());
            assertEquals(2, service.pending(CreatorPlatform.TWITCH).join().size());
        }
    }

    @Test void upgradeFromPreviousSchemaKeepsReportsAndNicknames() {
        UUID player = UUID.randomUUID();
        long report;
        try (var db = open()) {
            report = db.createReport(player, "Example", "keep history", "minecraft:overworld", 0, 64, 0).join();
            db.setCustomNickname(player, "Example", "Old nickname").join();
            db.submit(c -> { try (var s = c.createStatement()) {
                s.execute("DROP TABLE creator_link_requests"); s.execute("DROP TABLE creator_profiles");
                s.executeUpdate("DELETE FROM schema_migrations WHERE version=13");
            } return null; }).join();
        }
        try (var db = open()) {
            assertEquals("V013", db.schemaVersion());
            assertEquals("keep history", db.getReport(report).join().body());
            assertEquals("Old nickname", db.loadCustomNicknames().join().get(player));
            new SqlCreatorStore(db).setPrefix(player, "Example", "New prefix").join();
            assertEquals("Old nickname", db.loadCustomNicknames().join().get(player));
        }
    }
}
