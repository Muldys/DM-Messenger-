package dmmessenger.creators;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreatorServiceTest {
    @Test void boundedQueueRejectsOverflowAndRecoversAfterAnUnfinishedRepositoryOperationFails() {
        var blockedLoad = new CompletableFuture<Map<UUID, CreatorProfile>>();
        CreatorRepository repository = new CreatorRepository() {
            public CompletableFuture<Map<UUID, CreatorProfile>> loadProfiles() { return blockedLoad; }
            public CompletableFuture<CreatorProfile> setPrefix(UUID id, String name, String prefix) {
                return CompletableFuture.completedFuture(new CreatorProfile(id, name, prefix, "", "", false, false));
            }
            public CompletableFuture<CreatorLinkRequest> requestLink(UUID id, String name, CreatorPlatform platform, String url) { throw new UnsupportedOperationException(); }
            public CompletableFuture<CreatorProfile> confirmLink(CreatorPlatform platform, String name) { throw new UnsupportedOperationException(); }
            public CompletableFuture<CreatorProfile> setLive(UUID id, String name, CreatorPlatform platform, boolean live) { throw new UnsupportedOperationException(); }
            public CompletableFuture<List<CreatorLinkRequest>> pending(CreatorPlatform platform) { throw new UnsupportedOperationException(); }
        };
        var service = new CreatorService(repository);
        var loading = service.load();
        UUID player = UUID.randomUUID();
        var queued = new ArrayList<CompletableFuture<CreatorProfile>>();
        for (int i = 1; i < CreatorService.MAX_PENDING; i++) queued.add(service.setPrefix(player, "Example", "Prefix " + i));
        assertTrue(queued.stream().noneMatch(CompletableFuture::isDone));
        var overflow = assertThrows(CompletionException.class, () -> service.setPrefix(player, "Example", "Overflow").join());
        assertInstanceOf(RejectedExecutionException.class, overflow.getCause());
        blockedLoad.completeExceptionally(new IllegalStateException("Fixture load failed"));
        assertTrue(loading.isCompletedExceptionally());
        CompletableFuture.allOf(queued.toArray(CompletableFuture[]::new)).join();
        assertEquals("Recovered", service.setPrefix(player, "Example", "Recovered").join().customPrefix());
        assertEquals("Recovered", service.profile(player).customPrefix());
    }
}
