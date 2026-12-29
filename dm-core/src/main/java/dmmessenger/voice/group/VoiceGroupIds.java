package dmmessenger.voice.group;

import java.util.UUID;

/** Stable reversible namespace, independent of display names and the database backend. */
public final class VoiceGroupIds {
    private static final long NAMESPACE = 0x444d47524f555001L;
    private VoiceGroupIds() { }
    public static UUID fromDmId(long id) {
        if (id <= 0) throw new IllegalArgumentException("Positive DM group ID required");
        return new UUID(NAMESPACE, id);
    }
    public static long toDmId(UUID id) {
        return id != null && id.getMostSignificantBits() == NAMESPACE && id.getLeastSignificantBits() > 0
                ? id.getLeastSignificantBits() : -1;
    }
}
