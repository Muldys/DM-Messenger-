package dmmessenger.config;

public record MessengerOptions(
        boolean enabled,
        int maxMessageLength,
        int historyPageSize,
        boolean noticeOnJoin,
        boolean voiceEnabled,
        boolean localChatVoice,
        boolean globalChatVoice,
        boolean adminChatVoice,
        boolean groupsChatsVoice,
        int maxVoiceSeconds,
        int voiceCooldownSeconds,
        String voiceStorageDir,
        int maxVoiceStorageMb,
        boolean locatorHeads
) {
    public MessengerOptions(boolean enabled, int maxMessageLength, int historyPageSize, boolean noticeOnJoin,
            boolean voiceEnabled, boolean localChatVoice, boolean globalChatVoice, boolean adminChatVoice,
            boolean groupsChatsVoice, int maxVoiceSeconds, int voiceCooldownSeconds, String voiceStorageDir, int maxVoiceStorageMb) {
        this(enabled, maxMessageLength, historyPageSize, noticeOnJoin, voiceEnabled, localChatVoice, globalChatVoice,
                adminChatVoice, groupsChatsVoice, maxVoiceSeconds, voiceCooldownSeconds, voiceStorageDir, maxVoiceStorageMb, false);
    }
    public static final MessengerOptions DEFAULTS = new MessengerOptions(
            true, 500, 30, true, true, true, true, true, true, 60, 5, "voice", 512
    );

    public MessengerOptions withChatVoice(boolean moderation, boolean allowed) {
        return new MessengerOptions(enabled, maxMessageLength, historyPageSize, noticeOnJoin, voiceEnabled,
                moderation ? localChatVoice : allowed, moderation ? globalChatVoice : allowed,
                moderation ? allowed : adminChatVoice, groupsChatsVoice, maxVoiceSeconds,
                voiceCooldownSeconds, voiceStorageDir, maxVoiceStorageMb, locatorHeads);
    }
}
