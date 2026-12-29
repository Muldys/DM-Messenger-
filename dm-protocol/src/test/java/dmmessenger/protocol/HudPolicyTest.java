package dmmessenger.protocol;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HudPolicyTest {
    @Test void policyIsExactlyVersionedAndDoesNotTreatMalformedBooleansAsPermission() {
        assertTrue(HudPolicy.decode(HudPolicy.encode(true)));
        assertFalse(HudPolicy.decode(HudPolicy.encode(false)));
        for (byte[] bytes : new byte[][]{{}, {1}, {1,2}, {2,1}, {1,1,1}})
            assertThrows(IllegalArgumentException.class, () -> HudPolicy.decode(bytes));
    }
}
