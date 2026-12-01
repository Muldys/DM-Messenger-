package dmmessenger.config;

import java.util.List;

public record TabDefinition(String id, String displayName, String permission,
        String defaultChannel, boolean unreadCounter, List<String> channels) {
    public TabDefinition { channels = List.copyOf(channels); }
}
