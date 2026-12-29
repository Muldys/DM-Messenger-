package dmmessenger.format;

import dmmessenger.creators.CreatorProfile;

public final class CreatorBadge {
    public static final String TEXT = " ● LIVE";
    private CreatorBadge() { }
    public static int color(CreatorProfile profile) {
        return profile == null ? 0 : profile.liveColor();
    }
}
