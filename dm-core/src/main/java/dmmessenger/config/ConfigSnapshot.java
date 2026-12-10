package dmmessenger.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record ConfigSnapshot(DatabaseOptions database, Map<String, ChannelDefinition> channels,
        List<TabDefinition> tabs, Map<String, String> messages,
        Map<String, Boolean> permissionDefaults, Map<Integer, String> reportButtons,
        int maxGroupsPerPlayer, int maxGroupNameLength, String groupChatFormat,
        MessengerOptions messenger, SecurityOptions security, String customNicknamePrefix) {
    static final String FORMAT_NO_PERMISSION = "format.no_permission";
    static final Map<String, String> CHAT_MESSAGES = Map.of(
            "chat.unavailable", "[DM] Канал недоступен в этом мире или отключён.",
            "chat.repeat", "[DM] Не повторяйте одинаковые сообщения так часто.");

    public ConfigSnapshot {
        channels = Map.copyOf(channels);
        tabs = List.copyOf(tabs);
        if (!messages.containsKey(FORMAT_NO_PERMISSION)) {
            messages = new HashMap<>(messages);
            messages.put(FORMAT_NO_PERMISSION, "Для такого оформления нужно право {permission}.");
        }
        messages = new HashMap<>(messages);
        CHAT_MESSAGES.forEach(messages::putIfAbsent);
        messages = Map.copyOf(messages);
        permissionDefaults = Map.copyOf(permissionDefaults);
        reportButtons = Map.copyOf(reportButtons);
        if (messenger == null) messenger = MessengerOptions.DEFAULTS;
        if (security == null) security = SecurityOptions.DEFAULTS;
        if (customNicknamePrefix == null) customNicknamePrefix = "";
    }

    public ConfigSnapshot(DatabaseOptions database, Map<String, ChannelDefinition> channels,
            List<TabDefinition> tabs, Map<String, String> messages, Map<String, Boolean> permissionDefaults,
            Map<Integer, String> reportButtons, int maxGroupsPerPlayer, int maxGroupNameLength,
            String groupChatFormat, MessengerOptions messenger, SecurityOptions security) {
        this(database, channels, tabs, messages, permissionDefaults, reportButtons, maxGroupsPerPlayer,
                maxGroupNameLength, groupChatFormat, messenger, security, "");
    }

    public ConfigSnapshot(DatabaseOptions database, Map<String, ChannelDefinition> channels,
            List<TabDefinition> tabs, Map<String, String> messages, Map<String, Boolean> permissionDefaults,
            Map<Integer, String> reportButtons, int maxGroupsPerPlayer, int maxGroupNameLength,
            String groupChatFormat, MessengerOptions messenger) {
        this(database, channels, tabs, messages, permissionDefaults, reportButtons, maxGroupsPerPlayer,
                maxGroupNameLength, groupChatFormat, messenger, SecurityOptions.DEFAULTS);
    }

    public ConfigSnapshot(DatabaseOptions database, Map<String, ChannelDefinition> channels,
            List<TabDefinition> tabs, Map<String, String> messages,
            Map<String, Boolean> permissionDefaults, Map<Integer, String> reportButtons,
            int maxGroupsPerPlayer, int maxGroupNameLength, String groupChatFormat) {
        this(database, channels, tabs, messages, permissionDefaults, reportButtons,
                maxGroupsPerPlayer, maxGroupNameLength, groupChatFormat, MessengerOptions.DEFAULTS);
    }

    public ConfigSnapshot(DatabaseOptions database, Map<String, ChannelDefinition> channels,
            List<TabDefinition> tabs, Map<String, String> messages,
            Map<String, Boolean> permissionDefaults, Map<Integer, String> reportButtons) {
        this(database, channels, tabs, messages, permissionDefaults, reportButtons,
                5, 16, "&7[&b{channel}&7] {prefix}{player}{suffix}&7 » &f{message}", MessengerOptions.DEFAULTS);
    }

    public String message(String key) {
        String value = messages.get(key);
        if (value == null) throw new IllegalArgumentException("Неизвестный текст: " + key);
        return value;
    }

    public ConfigSnapshot withChatVoice(boolean moderation, boolean allowed) {
        return new ConfigSnapshot(database, channels, tabs, messages, permissionDefaults, reportButtons,
                maxGroupsPerPlayer, maxGroupNameLength, groupChatFormat,
                messenger.withChatVoice(moderation, allowed), security, customNicknamePrefix);
    }
}
