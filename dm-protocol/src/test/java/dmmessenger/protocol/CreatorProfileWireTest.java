package dmmessenger.protocol;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreatorProfileWireTest {
    @Test void approvedLinksAndIndependentLiveFlagsRoundTrip() {
        var profile = new CreatorProfileWire.Profile("9213f13c-435b-4dfd-8840-301b710124b9", "Creator",
                "https://www.youtube.com/@creator", "https://www.twitch.tv/creator", true, false);
        assertEquals(profile, CreatorProfileWire.decode(CreatorProfileWire.encode(profile)));
        assertEquals(CreatorProfileWire.Profile.clearAll(),
                CreatorProfileWire.decode(CreatorProfileWire.encode(CreatorProfileWire.Profile.clearAll())));
    }
    @Test void malformedDataCannotBecomeAProfileOrAReset() {
        byte[] valid = CreatorProfileWire.encode(CreatorProfileWire.Profile.clearAll());
        assertThrows(WireDecodeException.class, () -> CreatorProfileWire.decode(java.util.Arrays.copyOf(valid, valid.length - 1)));
        assertThrows(WireDecodeException.class, () -> CreatorProfileWire.decode(java.util.Arrays.copyOf(valid, valid.length + 1)));
        assertThrows(WireDecodeException.class, () -> CreatorProfileWire.decode(new byte[4097]));
        assertThrows(IllegalArgumentException.class, () -> new CreatorProfileWire.Profile("", "Creator", "", "", false, false));
        assertThrows(IllegalArgumentException.class, () -> new CreatorProfileWire.Profile(
                "9213f13c-435b-4dfd-8840-301b710124b9", "Creator", "", "", true, false));
    }
}
