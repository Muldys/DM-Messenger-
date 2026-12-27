package dmmessenger.messenger;

import dmmessenger.messenger.MessengerRepository.KnownPlayer;
import dmmessenger.messenger.MessengerRepository.SavedMessage;
import dmmessenger.moderation.ModerationRepository.ActiveMute;

import java.util.UUID;

/** Player lookup and presentation for private messaging. Called on the server thread. */
public interface PrivateMessagePlatform {
    /** A login identity. The session ID changes every time this player reconnects. */
    record Session(UUID uuid, String name, long sessionId) { }

    enum Notice {
        NO_PERMISSION, FORMAT_NO_PERMISSION, CHANNEL_DISABLED, PLAYER_NOT_FOUND, PLAYER_OFFLINE, SELF_MESSAGE, SELF_IGNORE,
        TARGET_DISABLED, IGNORED, NO_REPLY, THROTTLED, REPEATED_TEXT, SEND_FAILED, SAVE_FAILED, TOGGLE_ENABLED,
        TOGGLE_DISABLED, TOGGLE_FAILED, IGNORE_ADDED, IGNORE_REMOVED, IGNORE_FAILED
    }

    Session player(UUID uuid);
    Session onlinePlayer(String name);
    default KnownPlayer cachedPlayer(String name) { return null; }
    default KnownPlayer cachedPlayer(UUID uuid) { return null; }
    boolean active();
    boolean allowed(UUID uuid, String permission);
    ActiveMute activeMute(UUID uuid);
    void execute(Runnable action);
    /** A persisted ignore change; delivered even if the initiating player has since reconnected. */
    default void ignoreChanged(UUID player, UUID target) { }
    void notice(UUID recipient, Notice notice, String targetName, Throwable error);
    void muted(UUID recipient, ActiveMute mute);
    /** The receiver is null when the message should be handled as an offline delivery. */
    void delivered(Session sender, Session receiver, SavedMessage message, boolean fromGui);
}
