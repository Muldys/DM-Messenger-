package dmmessenger.chat;

import dmmessenger.config.ConfigSnapshot;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Current rights also constrain history, previews and unread counters. */
public final class ChannelAccess {
    private ChannelAccess() { }
    public static Set<String> readableTypes(ConfigSnapshot config, PlayerSnapshot player,
            boolean modded, Predicate<String> allowed) {
        if (player == null) return Set.of();
        return config.channels().values().stream()
                .filter(channel -> channel.enabled() && channel.textChannel() && channel.allowsWorld(player.world()))
                .filter(channel -> modded || !"modded_only".equals(channel.exposure()))
                .filter(channel -> allowed.test(channel.readPermission()))
                .map(dmmessenger.config.ChannelDefinition::id).collect(Collectors.toUnmodifiableSet());
    }
}
