package dmmessenger.protocol;

public final class WireLimits {
    public static final int MAX_STRING = 32_767;
    public static final int MAX_ACTION = 32;
    public static final int MAX_TARGET = 64;
    public static final int MAX_TEXT = 2_000;
    public static final int MAX_GROUP_ARGUMENT = 512;
    public static final int MAX_PASSWORD = 128;
    public static final int MAX_VOICE_BYTES = 1_048_576;

    private WireLimits() { }
}
