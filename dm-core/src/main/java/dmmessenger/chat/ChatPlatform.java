package dmmessenger.chat;

import dmmessenger.groups.GroupRepository.GroupDetails;
import dmmessenger.moderation.ModerationRepository.ActiveMute;
import java.util.List;
import java.util.UUID;

/** Platform lookup, rendering and delivery operations. Called on the server thread. */
public interface ChatPlatform<T> {
    PlayerSnapshot player(UUID uuid);
    List<PlayerSnapshot> players();
    boolean allowed(UUID uuid, String permission);
    boolean hasModClient(UUID uuid);
    void execute(Runnable action);
    T format(PlayerSnapshot sender, String channelId, String template, String body, GroupDetails group);
    T literal(String message);
    T systemMessage(String message);
    void deliver(UUID recipient, String tabId, T message);
    void notice(UUID recipient, String message);
    void throttled(UUID recipient);
    void muted(UUID recipient, ActiveMute mute);
    void log(String channel, String sender, String body);
}
