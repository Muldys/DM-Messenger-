package dmmessenger.paper;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class DeferredVoiceHandshakeTest {
    @Test void oneShotRequestSurvivesJoinAndChannelRegistrationInEitherOrder() {
        var queue = new DeferredVoiceHandshake();
        var id = UUID.randomUUID(); Object connection = new Object();
        byte[] request = {0, 0, 0, 20};
        var received = new ArrayList<DeferredVoiceHandshake.Request>();
        queue.offer(id, connection, request, 0);
        request[3] = 0;
        for (int tick = 0; tick < 5; tick++) queue.drain(tick, (player, owner) -> false, received::add);
        assertTrue(received.isEmpty());
        queue.drain(5, (player, owner) -> player.equals(id) && owner == connection, received::add);
        assertEquals(1, received.size());
        assertArrayEquals(new byte[]{0, 0, 0, 20}, received.getFirst().payload());
        queue.drain(6, (player, owner) -> true, received::add);
        assertEquals(1, received.size(), "No second authentication from one request");
    }
    @Test void reconnectCannotConsumePreviousConnectionRequestAndExpiredRequestsAreRemoved() {
        var queue = new DeferredVoiceHandshake();
        var id = UUID.randomUUID(); Object old = new Object(), fresh = new Object();
        var received = new ArrayList<DeferredVoiceHandshake.Request>();
        queue.offer(id, old, new byte[]{0, 0, 0, 20}, 0);
        queue.drain(1, (player, owner) -> owner == fresh, received::add);
        assertTrue(received.isEmpty());
        queue.remove(id);
        queue.offer(id, fresh, new byte[]{0, 0, 0, 20}, 2);
        queue.drain(3, (player, owner) -> owner == fresh, received::add);
        assertSame(fresh, received.getFirst().connection());
        queue.offer(id, fresh, new byte[]{0, 0, 0, 20}, 4);
        queue.drain(204, (player, owner) -> true, received::add);
        assertEquals(1, received.size());
    }
}
