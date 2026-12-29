package dmmessenger.creators;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Serializes profile mutations without blocking the server thread or publishing unsaved changes. */
public final class CreatorService {
    public static final int MAX_PENDING = 256;
    private final CreatorRepository repository;
    private final Map<UUID, CreatorProfile> profiles = new ConcurrentHashMap<>();
    private CompletableFuture<?> tail = CompletableFuture.completedFuture(null);
    private int pendingOperations;
    public CreatorService(CreatorRepository repository) { this.repository = java.util.Objects.requireNonNull(repository); }
    public CompletableFuture<Void> load() {
        return enqueue(() -> repository.loadProfiles().thenAccept(loaded -> { profiles.clear(); profiles.putAll(loaded); }));
    }
    public CreatorProfile profile(UUID player) { return profiles.get(player); }
    public Map<UUID, CreatorProfile> profiles() { return Map.copyOf(profiles); }
    public CompletableFuture<CreatorProfile> setPrefix(UUID player, String name, String raw) {
        return attempt(() -> {
            CreatorRules.player(player, name);
            String prefix = CreatorRules.prefix(raw);
            return enqueue(() -> repository.setPrefix(player, name, prefix).thenApply(this::remember));
        });
    }
    public CompletableFuture<CreatorLinkRequest> requestLink(UUID player, String name, CreatorPlatform platform, String raw) {
        return attempt(() -> {
            CreatorRules.player(player, name);
            String url = CreatorRules.channelUrl(platform, raw);
            return enqueue(() -> repository.requestLink(player, name, platform, url));
        });
    }
    public CompletableFuture<CreatorProfile> confirmLink(CreatorPlatform platform, String playerName) {
        return attempt(() -> {
            CreatorRules.playerName(playerName);
            java.util.Objects.requireNonNull(platform);
            return enqueue(() -> repository.confirmLink(platform, playerName).thenApply(this::remember));
        });
    }
    public CompletableFuture<CreatorProfile> setLive(UUID player, String name, CreatorPlatform platform, boolean live) {
        return attempt(() -> {
            CreatorRules.player(player, name);
            java.util.Objects.requireNonNull(platform);
            return enqueue(() -> repository.setLive(player, name, platform, live).thenApply(this::remember));
        });
    }
    public CompletableFuture<List<CreatorLinkRequest>> pending(CreatorPlatform platform) {
        return enqueue(() -> repository.pending(java.util.Objects.requireNonNull(platform)));
    }
    private CreatorProfile remember(CreatorProfile profile) { profiles.put(profile.playerUuid(), profile); return profile; }
    private synchronized <T> CompletableFuture<T> enqueue(Supplier<CompletableFuture<T>> operation) {
        if (pendingOperations >= MAX_PENDING)
            return CompletableFuture.failedFuture(new java.util.concurrent.RejectedExecutionException("Creator operation queue is full"));
        pendingOperations++;
        CompletableFuture<T> next = tail.handle((ignored, error) -> null).thenCompose(ignored -> operation.get());
        tail = next;
        next.whenComplete((value, error) -> { synchronized (this) { pendingOperations--; } });
        // Callers may cancel their view without releasing the serialized writer before SQL finishes.
        return next.copy();
    }
    private static <T> CompletableFuture<T> attempt(Supplier<CompletableFuture<T>> operation) {
        try { return operation.get(); }
        catch (RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }
}
