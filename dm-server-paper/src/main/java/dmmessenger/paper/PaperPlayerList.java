package dmmessenger.paper;

import dmmessenger.creators.CreatorProfile;
import dmmessenger.format.ChatTemplate;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;

/** Publishes server-owned Tab names without touching scoreboard teams. */
final class PaperPlayerList {
    private record Entry(Component original, Component applied) { }
    private final Map<Player, Entry> entries = new IdentityHashMap<>();

    static Component name(String realName, String nickname, String prefix, String suffix, CreatorProfile profile) {
        var context = new ChatTemplate.Context(nickname, realName, "", prefix, suffix,
                "", "", "", "", true, true, true, true);
        return PaperText.format("{prefix}{player}{suffix}", context, null, null, profile);
    }

    void update(Player player, Component desired) {
        if (desired == null) { restore(player); return; }
        Component current = player.playerListName();
        Entry previous = entries.get(player);
        if (!Objects.equals(current, desired)) player.playerListName(desired);
        entries.put(player, new Entry(previous == null ? current : previous.original(), desired));
    }

    void quit(Player player) { entries.remove(player); }

    private void restore(Player player) {
        Entry previous = entries.remove(player);
        if (previous != null && player.isOnline() && Objects.equals(player.playerListName(), previous.applied()))
            player.playerListName(previous.original());
    }

    void close() {
        for (Player player : entries.keySet().toArray(Player[]::new)) restore(player);
    }
}
