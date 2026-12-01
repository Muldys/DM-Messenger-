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
        int maxVoiceStorageMb
) {
    public static final MessengerOptions DEFAULTS = new MessengerOptions(
            true, 500, 30, true, true, true, true, true, true, 60, 5, "voice", 512
    );
}
