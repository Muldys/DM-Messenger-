package dmmessenger.moderation;

import java.util.UUID;

/** Only an exact, known account name in the first position identifies a report target. */
public record ReportInput(String original, String firstToken, String remainder) {
    public record Parsed(String body, UUID targetUuid, String targetName) { }

    public static ReportInput split(String input) {
        String text = input == null ? "" : input.strip();
        int end = 0;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        return new ReportInput(text, text.substring(0, end), text.substring(end).stripLeading());
    }

    public boolean mayBePlayerName() { return firstToken.matches("[A-Za-z0-9_]{1,16}"); }

    public Parsed resolve(UUID uuid, String canonicalName) {
        if (uuid != null && canonicalName != null && mayBePlayerName()
                && firstToken.equalsIgnoreCase(canonicalName))
            return new Parsed(remainder, uuid, canonicalName);
        return new Parsed(original, null, null);
    }
}
