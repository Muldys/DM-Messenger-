package dmmessenger.messenger;

import java.util.regex.Pattern;

/** Resolves the account name stored in a voice message entry. */
public final class VoiceMessageAuthor {
    private static final String ACCOUNT_NAME = "[A-Za-z0-9_]{1,16}";
    private static final Pattern NAME = Pattern.compile(ACCOUNT_NAME);
    private static final Pattern LEGACY = Pattern.compile("(?:\\[[LGЛГ]\\] )?(" + ACCOUNT_NAME + "): "
            + "(?:Voice message|Голосовое сообщение|\\[▶ (?:Голосовое|Voice) [0-9]+:[0-5][0-9]\\])");
    private static final Pattern PRIVATE_DIALOG = Pattern.compile(
            "[0-9A-Fa-f]{8}(?:-[0-9A-Fa-f]{4}){3}-[0-9A-Fa-f]{12}");

    private VoiceMessageAuthor() { }

    public static String resolve(String body, boolean outgoing, String dialogId, String peerName, String selfName) {
        if (isAccountName(body)) return body;
        if (body != null) {
            var legacy = LEGACY.matcher(body);
            if (legacy.matches()) return legacy.group(1);
        }
        if (outgoing) return isAccountName(selfName) ? selfName : "";
        if (isAccountName(peerName) && dialogId != null && PRIVATE_DIALOG.matcher(dialogId).matches()
                && !dialogId.substring(0, 8).equalsIgnoreCase(peerName)) return peerName;
        return "";
    }

    private static boolean isAccountName(String value) {
        return value != null && NAME.matcher(value).matches();
    }
}
