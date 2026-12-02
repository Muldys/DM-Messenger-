package dmmessenger.chat;

/** Resolves the text selector while keeping the configured global prefix as an override. */
public record GeneralChatMessage(boolean global, String text) {
    public static GeneralChatMessage resolve(String text, boolean selectedGlobal, String globalPrefix) {
        String message = text == null ? "" : text;
        if (globalPrefix != null && !globalPrefix.isEmpty() && message.startsWith(globalPrefix)) {
            return new GeneralChatMessage(true, message.substring(globalPrefix.length()).trim());
        }
        return new GeneralChatMessage(selectedGlobal, message);
    }
}
