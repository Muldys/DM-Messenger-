package dmmessenger.paper;

import org.bukkit.entity.Player;

/** Server-thread admission token for work that may finish after account logout. */
public interface PaperAccess {
    boolean current(Player player);
    default long session(Player player) { return current(player) ? 1L : 0L; }
    default boolean current(Player player, long session) { return session > 0 && session(player) == session; }
}
