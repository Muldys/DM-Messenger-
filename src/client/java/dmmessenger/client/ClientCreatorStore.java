package dmmessenger.client;

import dmmessenger.client.platform.ClientPlatform;
import dmmessenger.network.CreatorProfilePayload;
import dmmessenger.protocol.CreatorProfileWire.Profile;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;

/** Connection-local approved public channel links. Pending applications never reach this cache. */
public final class ClientCreatorStore {
    private static final Map<String, Profile> profiles = new LinkedHashMap<>();
    private static final Map<String, Profile> names = new java.util.HashMap<>();
    private ClientCreatorStore() { }

    public static void initialize(ClientPlatform platform) {
        platform.registerReceiver(CreatorProfilePayload.ID, (payload, handler) -> {
            if (handler == Minecraft.getInstance().getConnection()) update(payload.profile());
        });
        platform.onJoin(handler -> reset());
        platform.onDisconnect(handler -> reset());
    }

    public static synchronized void reset() { profiles.clear(); names.clear(); }

    static synchronized void update(Profile profile) {
        if (profile.playerUuid().isEmpty()) { reset(); return; }
        var old = profiles.remove(profile.playerUuid());
        if (old != null) names.remove(old.playerName().toLowerCase(Locale.ROOT), old);
        if (profile.youtubeUrl().isEmpty() && profile.twitchUrl().isEmpty()) return;
        while (profiles.size() >= 2048) {
            var first = profiles.entrySet().iterator().next();
            names.remove(first.getValue().playerName().toLowerCase(Locale.ROOT), first.getValue());
            profiles.remove(first.getKey());
        }
        profiles.put(profile.playerUuid(), profile);
        names.put(profile.playerName().toLowerCase(Locale.ROOT), profile);
    }

    public static synchronized URI channel(String playerName, boolean youtube) {
        if (playerName == null) return null;
        var profile = names.get(playerName.toLowerCase(Locale.ROOT));
        return profile == null ? null : safeUri(youtube ? profile.youtubeUrl() : profile.twitchUrl(), youtube);
    }

    private static URI safeUri(String url, boolean youtube) {
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawQuery() != null || uri.getFragment() != null
                    || uri.getPath() == null || uri.getPath().length() < 2) return null;
            host = host.toLowerCase(Locale.ROOT);
            boolean allowed = youtube ? java.util.Set.of("youtube.com", "www.youtube.com", "m.youtube.com").contains(host)
                    : java.util.Set.of("twitch.tv", "www.twitch.tv", "m.twitch.tv").contains(host);
            return allowed ? uri : null;
        } catch (IllegalArgumentException invalid) { return null; }
    }
}
