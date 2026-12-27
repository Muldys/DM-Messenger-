package dmmessenger.voice;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LiveVoiceHubTest {
    @Test void adaptersShareOneAudienceAndPreserveAudioAndEndFrames() {
        var hub = new LiveVoiceHub(32);
        Object plasmo = new Object(), simple = new Object(), dm = new Object();
        var alice = session("world", 0);
        var bob = session("world", 4);
        var carol = session("world", 8);
        var aliceFrames = new ArrayList<LiveVoiceHub.Delivery>();
        var bobFrames = new ArrayList<LiveVoiceHub.Delivery>();
        var carolFrames = new ArrayList<LiveVoiceHub.Delivery>();
        hub.register(plasmo, alice, "Alice", UUID.randomUUID(), aliceFrames::add);
        hub.register(simple, bob, "Bob", UUID.randomUUID(), bobFrames::add);
        hub.register(dm, carol, "Carol", UUID.randomUUID(), carolFrames::add);

        byte[] opus = {1, 2, 3};
        assertEquals(2, hub.send(plasmo, new LiveVoiceFrame(alice.playerId(), alice.sessionId(), 1, 32, opus)));
        opus[0] = 99;
        assertTrue(aliceFrames.isEmpty());
        assertEquals(1, bobFrames.size());
        assertEquals(1, carolFrames.size());
        assertArrayEquals(new byte[]{1, 2, 3}, bobFrames.getFirst().frame().opus());
        assertTrue(hub.canDeliver(simple, bobFrames.getFirst()));
        assertEquals("Alice", bobFrames.getFirst().source().name());
        assertEquals(2, hub.send(simple, LiveVoiceFrame.end(bob.playerId(), bob.sessionId(), 2, 32)));
        assertEquals(LiveVoiceFrame.Kind.END, aliceFrames.getFirst().frame().kind());
        assertEquals(2, carolFrames.size());
    }

    @Test void queuedFramesRevalidateWorldDistancePermissionsAndMutes() {
        var hub = new LiveVoiceHub(32);
        Object aliceOwner = new Object(), bobOwner = new Object();
        var alice = session("world", 0);
        var bob = session("world", 5);
        var pending = new ArrayList<LiveVoiceHub.Delivery>();
        hub.register(aliceOwner, alice, "Alice", UUID.randomUUID(), ignored -> {});
        hub.register(bobOwner, bob, "Bob", UUID.randomUUID(), pending::add);
        hub.send(aliceOwner, frame(alice));
        var delivery = pending.getFirst();
        assertTrue(hub.canDeliver(bobOwner, delivery));
        hub.update(bobOwner, changed(bob, "nether", 5, true, true, false, false));
        assertFalse(hub.canDeliver(bobOwner, delivery));
        hub.update(bobOwner, changed(bob, "world", 33, true, true, false, false));
        assertFalse(hub.canDeliver(bobOwner, delivery));
        hub.update(bobOwner, changed(bob, "world", 5, true, false, false, false));
        assertFalse(hub.canDeliver(bobOwner, delivery));
        hub.update(bobOwner, bob);
        hub.update(aliceOwner, changed(alice, "world", 0, true, true, true, false));
        assertFalse(hub.canDeliver(bobOwner, delivery));
        assertEquals(0, hub.send(aliceOwner, frame(alice)));
    }

    @Test void replacingSenderTransportInvalidatesQueuedFramesAndOldOwnerOperations() {
        var hub = new LiveVoiceHub(32);
        Object oldPlasmo = new Object(), newSimple = new Object(), listenerOwner = new Object();
        var alice = session("world", 0);
        var listener = session("world", 5);
        var pending = new ArrayList<LiveVoiceHub.Delivery>();
        UUID oldSource = UUID.randomUUID(), newSource = UUID.randomUUID();
        hub.register(oldPlasmo, alice, "Alice", oldSource, ignored -> {});
        hub.register(listenerOwner, listener, "Listener", UUID.randomUUID(), pending::add);
        hub.send(oldPlasmo, frame(alice));
        hub.register(newSimple, alice, "Alice", newSource, ignored -> {});
        assertFalse(hub.canDeliver(listenerOwner, pending.getFirst()));
        assertEquals(0, hub.send(oldPlasmo, frame(alice)));
        assertFalse(hub.update(oldPlasmo, alice));
        assertFalse(hub.disconnect(oldPlasmo, alice.playerId(), alice.sessionId()));
        assertNull(hub.source(oldSource));
        assertEquals(newSource, hub.sourceForPlayer(alice.playerId()).sourceId());
        hub.send(newSimple, frame(alice));
        assertEquals(2, pending.size());
        assertTrue(hub.canDeliver(listenerOwner, pending.getLast()));
    }

    @Test void replacingRecipientEvenWithSameGameSessionAndSourceIdInvalidatesQueuedFrame() {
        var hub = new LiveVoiceHub(32);
        Object sender = new Object(), oldOwner = new Object(), newOwner = new Object();
        var alice = session("world", 0);
        var bob = session("world", 1);
        var pending = new ArrayList<LiveVoiceHub.Delivery>();
        UUID sourceId = UUID.randomUUID();
        hub.register(sender, alice, "Alice", UUID.randomUUID(), ignored -> {});
        hub.register(oldOwner, bob, "Bob", sourceId, pending::add);
        hub.send(sender, frame(alice));
        hub.register(newOwner, bob, "Bob", sourceId, pending::add);
        assertFalse(hub.canDeliver(oldOwner, pending.getFirst()));
        assertFalse(hub.canDeliver(newOwner, pending.getFirst()));
        hub.send(sender, frame(alice));
        assertEquals(2, pending.size());
        assertTrue(hub.canDeliver(newOwner, pending.getLast()));
    }

    @Test void reconnectRejectsOldGameSessionAndSourceMetadataFollowsCurrentPolicy() {
        var hub = new LiveVoiceHub(32);
        Object owner = new Object();
        var old = session("world", 0);
        UUID sourceId = UUID.randomUUID();
        hub.register(owner, old, "Alice", sourceId, ignored -> {});
        var fresh = new LiveVoiceSession(old.playerId(), UUID.randomUUID(), "world", 0, 0, 0, true, true, false, false);
        hub.register(owner, fresh, "Alice", sourceId, ignored -> {});
        assertFalse(hub.update(owner, old));
        assertFalse(hub.disconnect(owner, old.playerId(), old.sessionId()));
        assertEquals(0, hub.send(owner, frame(old)));
        var muted = changed(fresh, "world", 0, false, true, true, false);
        assertTrue(hub.update(owner, muted));
        assertEquals(muted, hub.source(sourceId).session());
        assertTrue(hub.disconnect(owner, fresh.playerId(), fresh.sessionId()));
        assertTrue(hub.sources().isEmpty());
    }

    @Test void sourceMetadataIsLimitedToCurrentAudibleAudience() {
        var hub = new LiveVoiceHub(16);
        Object sender = new Object(), listener = new Object();
        var alice = session("world", 0);
        var bob = session("world", 5);
        UUID sourceId = UUID.randomUUID();
        hub.register(sender, alice, "Alice", sourceId, ignored -> {});
        hub.register(listener, bob, "Bob", UUID.randomUUID(), ignored -> {});
        assertNotNull(hub.audibleSource(listener, sourceId));
        assertNull(hub.audibleSource(new Object(), sourceId));
        hub.update(listener, changed(bob, "world", 20, true, true, false, false));
        assertNull(hub.audibleSource(listener, sourceId));
    }

    @Test void platformSnapshotImmediatelyInvalidatesQueuedFramesBeforeTransportRefresh() {
        var hub = new LiveVoiceHub(32);
        Object sender = new Object(), listener = new Object();
        var alice = session("world", 0);
        var bob = session("world", 5);
        var pending = new ArrayList<LiveVoiceHub.Delivery>();
        hub.publishPlayers(List.of(alice, bob));
        hub.register(sender, alice, "Alice", UUID.randomUUID(), ignored -> {});
        hub.register(listener, bob, "Bob", UUID.randomUUID(), pending::add);
        hub.send(sender, frame(alice));
        var delivery = pending.getFirst();

        hub.publishPlayers(List.of(changed(alice, "world", 0, true, true, true, false), bob));
        assertFalse(hub.canDeliver(listener, delivery));
        // A worker still using its previous snapshot cannot undo the platform's new mute.
        assertTrue(hub.update(sender, alice));
        assertFalse(hub.canDeliver(listener, delivery));
        assertEquals(0, hub.send(sender, frame(alice)));
        hub.publishPlayers(List.of(alice, changed(bob, "nether", 5, true, true, false, false)));
        assertTrue(hub.update(listener, bob));
        assertFalse(hub.canDeliver(listener, delivery));
        hub.publishPlayers(List.of(alice, changed(bob, "world", 40, true, true, false, false)));
        assertFalse(hub.canDeliver(listener, delivery));
        hub.publishPlayers(List.of(alice, changed(bob, "world", 5, true, false, false, false)));
        assertFalse(hub.canDeliver(listener, delivery));
        hub.publishPlayers(List.of(alice, bob));
        assertTrue(hub.canDeliver(listener, delivery));
    }

    @Test void authoritativeReconnectOrQuitRejectsOldRegistrationAndStaleWorkerUpdates() {
        var hub = new LiveVoiceHub(32);
        Object owner = new Object();
        var old = session("world", 0);
        UUID sourceId = UUID.randomUUID();
        hub.publishPlayers(List.of(old));
        hub.register(owner, old, "Alice", sourceId, ignored -> {});
        var fresh = new LiveVoiceSession(old.playerId(), UUID.randomUUID(), "world", 0, 0, 0, true, true, false, false);
        hub.publishPlayers(List.of(fresh));
        assertTrue(hub.sources().isEmpty());
        hub.register(owner, old, "Alice", sourceId, ignored -> {});
        assertTrue(hub.sources().isEmpty());
        assertFalse(hub.update(owner, old));
        hub.register(owner, fresh, "Alice", sourceId, ignored -> {});
        assertEquals(fresh, hub.source(sourceId).session());
        hub.publishPlayers(List.of());
        assertNull(hub.source(sourceId));
        assertEquals(0, hub.send(owner, frame(fresh)));
    }

    private static LiveVoiceSession session(String world, double x) {
        return new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), world, x, 0, 0, true, true, false, false);
    }

    private static LiveVoiceSession changed(LiveVoiceSession session, String world, double x,
                                             boolean send, boolean receive, boolean muted, boolean deafened) {
        return new LiveVoiceSession(session.playerId(), session.sessionId(), world, x, 0, 0, send, receive, muted, deafened);
    }

    private static LiveVoiceFrame frame(LiveVoiceSession session) {
        return new LiveVoiceFrame(session.playerId(), session.sessionId(), 1, 32, new byte[]{1});
    }
}
