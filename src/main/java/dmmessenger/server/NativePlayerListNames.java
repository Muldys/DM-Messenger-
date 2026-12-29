package dmmessenger.server;

import dmmessenger.creators.CreatorProfile;
import dmmessenger.format.ChatFormatter;
import dmmessenger.format.FormattingPermissions;
import net.minecraft.network.chat.Component;

import java.util.function.Predicate;

/** Uses the same effective identity and rendering rules as native chat. */
final class NativePlayerListNames {
    private static final ChatFormatter FORMATTER = new ChatFormatter();

    private NativePlayerListNames() { }

    static Component format(boolean authorized, String realName, String uuid, String prefix, String suffix,
                            String nickname, String nicknameMarker, Predicate<String> allowed, CreatorProfile profile) {
        if (!authorized) return null;
        String display = FormattingPermissions.nickname(nickname, realName, allowed, nicknameMarker);
        var context = new ChatFormatter.Context(display, realName, uuid, prefix, suffix,
                "", "", "", "", true, true, true, true);
        return FORMATTER.format("{prefix}{player}{suffix}", context, null, null, profile);
    }
}
