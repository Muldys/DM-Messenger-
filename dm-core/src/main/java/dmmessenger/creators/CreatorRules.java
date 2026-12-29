package dmmessenger.creators;

import dmmessenger.format.TextFormatter;
import dmmessenger.security.InputRules;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.UUID;

/** Bounded syntax checks only. Ownership and publication require administrator approval. */
public final class CreatorRules {
    public static final int MAX_PREFIX_RAW = InputRules.MAX_TEXT;
    public static final int MAX_PREFIX_VISIBLE = 32;
    public static final int MAX_URL = 512;
    private CreatorRules() { }

    public static void player(UUID uuid, String name) {
        if (uuid == null) throw new CreatorException(CreatorException.Code.INVALID_PLAYER);
        playerName(name);
    }
    public static void playerName(String name) {
        if (name == null || !name.matches("[A-Za-z0-9_]{1,16}"))
            throw new CreatorException(CreatorException.Code.INVALID_PLAYER);
    }

    public static String prefix(String raw) {
        if (raw == null) return null;
        if (!InputRules.text(raw, MAX_PREFIX_RAW, false) || raw.indexOf('\u00a7') >= 0)
            throw new CreatorException(CreatorException.Code.INVALID_PREFIX);
        String normalized = raw.strip();
        String visible = TextFormatter.parseDecoratedName(normalized).plainText();
        if (visible.isBlank() || visible.codePointCount(0, visible.length()) > MAX_PREFIX_VISIBLE)
            throw new CreatorException(CreatorException.Code.INVALID_PREFIX);
        return normalized;
    }

    public static String channelUrl(CreatorPlatform platform, String raw) {
        if (platform == null || !InputRules.text(raw, MAX_URL, false) || !raw.equals(raw.strip()))
            throw new CreatorException(CreatorException.Code.INVALID_URL);
        try {
            URI uri = new URI(raw);
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getRawUserInfo() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || uri.getRawPath() == null || uri.getRawPath().contains("%")) return invalidUrl();
            host = host.toLowerCase(Locale.ROOT);
            String path = uri.getPath();
            if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if (platform == CreatorPlatform.TWITCH) {
                if (!(host.equals("twitch.tv") || host.equals("www.twitch.tv"))
                        || !path.matches("/[A-Za-z0-9_]{3,25}") || reservedTwitch(path.substring(1))) return invalidUrl();
                return "https://www.twitch.tv/" + path.substring(1).toLowerCase(Locale.ROOT);
            }
            if (!(host.equals("youtube.com") || host.equals("www.youtube.com") || host.equals("m.youtube.com")))
                return invalidUrl();
            if (!path.matches("/(?:@[\\p{L}\\p{N}_.\\-·]{3,30}|channel/UC[A-Za-z0-9_-]{22}|(?:c|user)/[A-Za-z0-9_.-]{1,100})"))
                return invalidUrl();
            return "https://www.youtube.com" + path;
        } catch (URISyntaxException | IllegalArgumentException error) { return invalidUrl(); }
    }

    private static boolean reservedTwitch(String login) {
        return java.util.Set.of("directory", "downloads", "settings", "inventory", "subscriptions", "wallet",
                "videos", "search", "jobs", "p", "turbo", "products", "store", "login", "signup")
                .contains(login.toLowerCase(Locale.ROOT));
    }
    private static String invalidUrl() { throw new CreatorException(CreatorException.Code.INVALID_URL); }
}
