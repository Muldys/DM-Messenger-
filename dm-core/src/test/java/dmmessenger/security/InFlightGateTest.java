package dmmessenger.security;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class InFlightGateTest {
    @Test void duplicateConcurrentAndGlobalWorkAreBoundedAndReleaseIsIdempotent() {
        var gate = new InFlightGate();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var first = gate.acquire(a, 1, 2, 3);
        assertNotNull(first);
        assertNull(gate.acquire(a, 1, 2, 3));
        var second = gate.acquire(a, 2, 2, 3);
        assertNotNull(second);
        assertNull(gate.acquire(a, 3, 2, 3));
        var third = gate.acquire(b, 1, 2, 3);
        assertNotNull(third);
        assertNull(gate.acquire(b, 2, 2, 3));
        first.close(); first.close();
        var replacement = gate.acquire(b, 2, 2, 3);
        assertNotNull(replacement);
        assertNull(gate.acquire(UUID.randomUUID(), 1, 2, 3));
        second.close(); third.close(); replacement.close();
        assertNotNull(gate.acquire(a, 1, 2, 3));
    }
}
