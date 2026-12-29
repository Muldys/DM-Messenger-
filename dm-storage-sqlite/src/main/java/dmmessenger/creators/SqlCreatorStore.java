package dmmessenger.creators;

import dmmessenger.database.SqlDialect;
import dmmessenger.database.SqliteStore;
import java.sql.Connection;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Writer transactions serialize profile/request changes on either supported database backend. */
public final class SqlCreatorStore implements CreatorRepository {
    private static final String COLUMNS = "player_uuid, player_name, custom_prefix, youtube_url, twitch_url, youtube_live, twitch_live";
    private final SqliteStore store;
    public SqlCreatorStore(SqliteStore store) { this.store = java.util.Objects.requireNonNull(store); }

    @Override public CompletableFuture<Map<UUID, CreatorProfile>> loadProfiles() {
        return store.submitRead(c -> {
            var profiles = new LinkedHashMap<UUID, CreatorProfile>();
            try (var query = c.createStatement(); var rows = query.executeQuery("SELECT " + COLUMNS + " FROM creator_profiles")) {
                while (rows.next()) {
                    CreatorProfile profile = profile(rows);
                    profiles.put(profile.playerUuid(), profile);
                }
            }
            return Map.copyOf(profiles);
        });
    }

    @Override public CompletableFuture<CreatorProfile> setPrefix(UUID player, String name, String raw) {
        try {
            CreatorRules.player(player, name);
            String prefix = CreatorRules.prefix(raw);
            return write(c -> {
                ensure(c, player, name);
                try (var update = c.prepareStatement("UPDATE creator_profiles SET custom_prefix=? WHERE player_uuid=?")) {
                    update.setString(1, prefix); update.setString(2, player.toString()); update.executeUpdate();
                }
                return load(c, player);
            });
        } catch (RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }

    @Override public CompletableFuture<CreatorLinkRequest> requestLink(UUID player, String name, CreatorPlatform platform, String raw) {
        try {
            CreatorRules.player(player, name);
            String url = CreatorRules.channelUrl(platform, raw);
            long requestedAt = System.currentTimeMillis();
            return write(c -> {
                ensure(c, player, name);
                String sql = "INSERT INTO creator_link_requests(player_uuid,platform,player_name,url,requested_at) VALUES(?,?,?,?,?) "
                        + SqlDialect.of(c).upsert("player_uuid,platform", "player_name", "url", "requested_at");
                try (var insert = c.prepareStatement(sql)) {
                    insert.setString(1, player.toString()); insert.setString(2, platform.name());
                    insert.setString(3, name); insert.setString(4, url); insert.setLong(5, requestedAt);
                    insert.executeUpdate();
                }
                return new CreatorLinkRequest(player, name, platform, url, requestedAt);
            });
        } catch (RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }

    @Override public CompletableFuture<CreatorProfile> confirmLink(CreatorPlatform platform, String name) {
        try {
            CreatorRules.playerName(name);
            java.util.Objects.requireNonNull(platform);
            return write(c -> {
                CreatorLinkRequest request = null;
                try (var query = c.prepareStatement("SELECT player_uuid,player_name,platform,url,requested_at FROM creator_link_requests "
                        + "WHERE platform=? AND LOWER(player_name)=? LIMIT 2")) {
                    query.setString(1, platform.name()); query.setString(2, name.toLowerCase(java.util.Locale.ROOT));
                    try (var rows = query.executeQuery()) {
                        if (!rows.next()) throw new CreatorException(CreatorException.Code.NO_PENDING_REQUEST);
                        request = request(rows);
                        if (rows.next()) throw new CreatorException(CreatorException.Code.AMBIGUOUS_REQUEST);
                    }
                }
                String url = CreatorRules.channelUrl(platform, request.url());
                String column = platform == CreatorPlatform.YOUTUBE ? "youtube_url" : "twitch_url";
                try (var update = c.prepareStatement("UPDATE creator_profiles SET " + column + "=?, player_name=? WHERE player_uuid=?")) {
                    update.setString(1, url); update.setString(2, request.playerName()); update.setString(3, request.playerUuid().toString());
                    if (update.executeUpdate() != 1) throw new IllegalStateException("Creator profile is missing");
                }
                try (var delete = c.prepareStatement("DELETE FROM creator_link_requests WHERE player_uuid=? AND platform=?")) {
                    delete.setString(1, request.playerUuid().toString()); delete.setString(2, platform.name());
                    if (delete.executeUpdate() != 1) throw new IllegalStateException("Creator request disappeared");
                }
                return load(c, request.playerUuid());
            });
        } catch (RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }

    @Override public CompletableFuture<CreatorProfile> setLive(UUID player, String name, CreatorPlatform platform, boolean live) {
        try {
            CreatorRules.player(player, name);
            java.util.Objects.requireNonNull(platform);
            return write(c -> {
                CreatorProfile profile = load(c, player);
                String approved = profile == null ? "" : platform == CreatorPlatform.YOUTUBE ? profile.youtubeUrl() : profile.twitchUrl();
                if (approved.isEmpty()) throw new CreatorException(CreatorException.Code.NO_APPROVED_CHANNEL);
                String column = platform == CreatorPlatform.YOUTUBE ? "youtube_live" : "twitch_live";
                try (var update = c.prepareStatement("UPDATE creator_profiles SET " + column + "=?, player_name=? WHERE player_uuid=?")) {
                    update.setInt(1, live ? 1 : 0); update.setString(2, name); update.setString(3, player.toString()); update.executeUpdate();
                }
                return load(c, player);
            });
        } catch (RuntimeException error) { return CompletableFuture.failedFuture(error); }
    }

    @Override public CompletableFuture<List<CreatorLinkRequest>> pending(CreatorPlatform platform) {
        java.util.Objects.requireNonNull(platform);
        return store.submitRead(c -> {
            var requests = new ArrayList<CreatorLinkRequest>();
            try (var query = c.prepareStatement("SELECT player_uuid,player_name,platform,url,requested_at FROM creator_link_requests "
                    + "WHERE platform=? ORDER BY requested_at DESC, player_uuid LIMIT 1000")) {
                query.setString(1, platform.name());
                try (var rows = query.executeQuery()) { while (rows.next()) requests.add(request(rows)); }
            }
            return List.copyOf(requests);
        });
    }

    private static void ensure(Connection c, UUID player, String name) throws Exception {
        String sql = "INSERT INTO creator_profiles(player_uuid,player_name) VALUES(?,?) "
                + SqlDialect.of(c).upsert("player_uuid", "player_name");
        try (var insert = c.prepareStatement(sql)) {
            insert.setString(1, player.toString()); insert.setString(2, name); insert.executeUpdate();
        }
    }
    private static CreatorProfile load(Connection c, UUID player) throws Exception {
        try (var query = c.prepareStatement("SELECT " + COLUMNS + " FROM creator_profiles WHERE player_uuid=?")) {
            query.setString(1, player.toString());
            try (var rows = query.executeQuery()) { return rows.next() ? profile(rows) : null; }
        }
    }
    private static CreatorProfile profile(ResultSet rows) throws Exception {
        return new CreatorProfile(UUID.fromString(rows.getString("player_uuid")), rows.getString("player_name"),
                rows.getString("custom_prefix"), rows.getString("youtube_url"), rows.getString("twitch_url"),
                rows.getInt("youtube_live") != 0, rows.getInt("twitch_live") != 0);
    }
    private static CreatorLinkRequest request(ResultSet rows) throws Exception {
        return new CreatorLinkRequest(UUID.fromString(rows.getString("player_uuid")), rows.getString("player_name"),
                CreatorPlatform.valueOf(rows.getString("platform")), rows.getString("url"), rows.getLong("requested_at"));
    }
    private <T> CompletableFuture<T> write(SqliteStore.SqlWork<T> work) {
        return store.submit(c -> {
            boolean local = c.getAutoCommit();
            if (local) c.setAutoCommit(false);
            try {
                T result = work.run(c);
                if (local) c.commit();
                return result;
            } catch (Exception | Error failure) {
                if (local) try { c.rollback(); } catch (Exception rollback) { failure.addSuppressed(rollback); }
                throw failure;
            } finally { if (local) c.setAutoCommit(true); }
        });
    }
}
