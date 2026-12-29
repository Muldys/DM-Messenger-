package dmmessenger.creators;

import java.util.Objects;
import java.util.UUID;

/** Public profile contains approved channel links only; requests have a separate model. */
public record CreatorProfile(UUID playerUuid, String playerName, String customPrefix,
                             String youtubeUrl, String twitchUrl, boolean youtubeLive, boolean twitchLive) {
    public CreatorProfile {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(playerName, "playerName");
        youtubeUrl = youtubeUrl == null ? "" : youtubeUrl;
        twitchUrl = twitchUrl == null ? "" : twitchUrl;
        if (youtubeUrl.isEmpty()) youtubeLive = false;
        if (twitchUrl.isEmpty()) twitchLive = false;
    }
    public static CreatorProfile empty(UUID uuid, String name) {
        return new CreatorProfile(uuid, name, null, "", "", false, false);
    }
    public boolean hasChannels() { return !youtubeUrl.isEmpty() || !twitchUrl.isEmpty(); }
    public boolean hasLive() { return youtubeLive || twitchLive; }
    public int liveColor() { return !hasLive() ? 0 : youtubeLive && twitchLive ? 0x2F80ED : youtubeLive ? 0xFF3B30 : 0x9146FF; }
}
