package dmmessenger.groups;

/** Values deliberately match Simple Voice Chat group types. */
public enum GroupVoiceMode {
    NORMAL, OPEN, ISOLATED;
    public boolean hearsProximity() { return this != ISOLATED; }
    public boolean broadcastsProximity() { return this == OPEN; }
    public static GroupVoiceMode fromWire(int value) {
        if (value < 0 || value >= values().length) throw new IllegalArgumentException("Unknown group voice mode");
        return values()[value];
    }
}
