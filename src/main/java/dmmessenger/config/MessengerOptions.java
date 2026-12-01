package dmmessenger.config;

public record MessengerOptions(
        boolean enabled,
        int maxMessageLength,
        int historyPageSize,
        boolean noticeOnJoin,
        boolean voiceEnabled,
        int maxVoiceSeconds,
        int voiceCooldownSeconds,
        String voiceStorageDir,
        int maxVoiceStorageMb
) {
    public static final MessengerOptions DEFAULTS = new MessengerOptions(
            true, 500, 30, true, true, 60, 5, "voice", 512
    );
}
