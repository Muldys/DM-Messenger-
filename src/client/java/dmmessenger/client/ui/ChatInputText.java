package dmmessenger.client.ui;

/** Preserves the slash and command word; every argument is available for user-selected formatting. */
public final class ChatInputText {
    private ChatInputText() {}

    public record Range(int start, int end) {
        public String text(String raw) {
            return raw.substring(start, end);
        }

        Range withSelection(int cursor, int anchor) {
            if (cursor == anchor) return this;
            int from = Math.max(start, Math.min(cursor, anchor));
            int to = Math.min(end, Math.max(cursor, anchor));
            return from < to ? new Range(from, to) : null;
        }
    }

    public static boolean isCommand(String raw) {
        if (raw == null) return false;
        int start = skipWhitespace(raw, 0);
        return start < raw.length() && raw.charAt(start) == '/';
    }

    static Range plainBody(String raw) {
        return new Range(raw.startsWith("!") ? 1 : 0, raw.length());
    }

    public static Range chatBody(String raw) {
        if (raw == null) return null;
        if (!isCommand(raw)) return plainBody(raw);
        int commandStart = skipWhitespace(raw, 0) + 1;
        int commandEnd = tokenEnd(raw, commandStart);
        if (commandEnd == commandStart || commandEnd == raw.length()) return null;
        return new Range(skipWhitespace(raw, commandEnd), raw.length());
    }

    private static int tokenEnd(String raw, int start) {
        while (start < raw.length() && !Character.isWhitespace(raw.charAt(start))) start++;
        return start;
    }

    private static int skipWhitespace(String raw, int start) {
        while (start < raw.length() && Character.isWhitespace(raw.charAt(start))) start++;
        return start;
    }
}
