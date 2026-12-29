package dmmessenger.protocol;

/** Optional plugin channel advertised by clients that understand the HUD permission. */
public final class HudPolicy {
    public static final String CHANNEL = "dm_messenger:hud_policy";
    public static final int VERSION = 1;
    private HudPolicy() { }
    public static byte[] encode(boolean heads) { return new byte[]{VERSION, (byte) (heads ? 1 : 0)}; }
    public static boolean decode(byte[] payload) {
        if (payload.length != 2 || payload[0] != VERSION || (payload[1] != 0 && payload[1] != 1))
            throw new IllegalArgumentException("Invalid HUD policy");
        return payload[1] != 0;
    }
}
