package dmmessenger.moderation;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses mute durations (e.g., 10s, 15m, 2h, 7d, perm) and formats remaining mute time.
 */
public final class MuteDurationParser {
    private static final Pattern TOKEN = Pattern.compile("^(\\d+)([smhd])$", Pattern.CASE_INSENSITIVE);
    private static final long MAX_DURATION_MILLIS = 3650L * 24 * 60 * 60 * 1000; // 10 years cap

    public record ParsedMuteArgs(Long durationMillis, String reason) {
    }

    private MuteDurationParser() {
    }

    /** Treats an unrecognized first token as part of the reason, with no expiry. */
    public static ParsedMuteArgs parseArgs(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return new ParsedMuteArgs(null, null);
        }
        String trimmed = rawArgs.trim();
        int space = trimmed.indexOf(' ');
        String first = space < 0 ? trimmed : trimmed.substring(0, space);
        String rest = space < 0 ? "" : trimmed.substring(space + 1).trim();
        String reason = rest.isEmpty() ? null : rest;

        String lower = first.toLowerCase(Locale.ROOT);
        if ("perm".equals(lower) || "forever".equals(lower)) {
            return new ParsedMuteArgs(null, reason);
        }

        Long parsed = parseDurationMillis(lower);
        if (parsed != null) {
            return new ParsedMuteArgs(parsed, reason);
        }
        return new ParsedMuteArgs(null, trimmed);
    }

    /** Returns null for invalid tokens and caps valid durations at ten years. */
    public static Long parseDurationMillis(String token) {
        if (token == null || token.isBlank()) return null;
        Matcher m = TOKEN.matcher(token.trim());
        if (!m.matches()) return null;
        long amount;
        try {
            amount = Long.parseLong(m.group(1));
        } catch (NumberFormatException e) {
            return null;
        }
        if (amount <= 0) return null;
        long unitMillis = switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "s" -> 1_000L;
            case "m" -> 60_000L;
            case "h" -> 3_600_000L;
            case "d" -> 86_400_000L;
            default -> 0L;
        };
        if (unitMillis <= 0 || amount > MAX_DURATION_MILLIS / unitMillis) {
            return MAX_DURATION_MILLIS;
        }
        return amount * unitMillis;
    }

    public static String formatDuration(long millis) {
        if (millis <= 0) return "1с";
        long totalSeconds = Math.max(1, (millis + 999) / 1000);
        long days = totalSeconds / 86400;
        long hours = (totalSeconds % 86400) / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;

        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("д ");
        if (hours > 0) sb.append(hours).append("ч ");
        if (minutes > 0 && days == 0) sb.append(minutes).append("м ");
        if (seconds > 0 && days == 0 && hours == 0) sb.append(seconds).append("с");
        return sb.toString().trim();
    }

    public static String formatRemaining(Long expiresAtMillis, long nowMillis) {
        if (expiresAtMillis == null) return "навсегда";
        return formatDuration(Math.max(1000L, expiresAtMillis - nowMillis));
    }
}
