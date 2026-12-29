package dmmessenger.creators;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface CreatorRepository {
    CompletableFuture<Map<UUID, CreatorProfile>> loadProfiles();
    CompletableFuture<CreatorProfile> setPrefix(UUID player, String name, String prefix);
    CompletableFuture<CreatorLinkRequest> requestLink(UUID player, String name, CreatorPlatform platform, String url);
    CompletableFuture<CreatorProfile> confirmLink(CreatorPlatform platform, String playerName);
    CompletableFuture<CreatorProfile> setLive(UUID player, String name, CreatorPlatform platform, boolean live);
    CompletableFuture<List<CreatorLinkRequest>> pending(CreatorPlatform platform);
}
