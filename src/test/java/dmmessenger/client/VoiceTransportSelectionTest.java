package dmmessenger.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VoiceTransportSelectionTest {
    @Test void dmOrNativePlasmoAdvertisementPreventsCompetingSimpleUdpAuthentication() {
        var selection = new VoiceTransportSelection(0);
        assertFalse(selection.probeSimple(2_000_000_000L, true));
        assertFalse(selection.simple());
        assertEquals(VoiceTransportSelection.Protocol.PLASMO, selection.protocol());
    }
    @Test void aProbeDoesNotLockTheConnectionBeforeTheServerActuallyAnswers() {
        var selection = new VoiceTransportSelection(0);
        assertFalse(selection.probeSimple(1_000_000_000L, false));
        assertTrue(selection.probeSimple(1_500_000_000L, false));
        assertTrue(selection.plasmo());
        assertFalse(selection.simple());
    }
    @Test void nativeSimpleLocksOutLatePlasmoAndDiscoveryTrafficIsBounded() {
        var selection = new VoiceTransportSelection(0);
        assertTrue(selection.simple()); assertFalse(selection.plasmo());
        assertFalse(selection.probeSimple(9_000_000_000L, true));
        var vanilla = new VoiceTransportSelection(0);
        int requests = 0;
        for (long now = 0; now < 30_000_000_000L; now += 100_000_000L) if (vanilla.probeSimple(now, false)) requests++;
        assertEquals(5, requests);
    }
}
