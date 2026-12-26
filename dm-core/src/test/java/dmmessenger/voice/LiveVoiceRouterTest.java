package dmmessenger.voice;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class LiveVoiceRouterTest {
    @Test void serverCapsRequestedRadiusAndUsesAllThreeCoordinates() {
        var router = new LiveVoiceRouter(16);
        var sender = session("world", 0, 0, 0);
        var boundary = session("world", 0, 16, 0);
        var beyond = session("world", 0, 16.01, 0);
        var diagonalBeyond = session("world", 12, 0, 12);
        connect(router, sender, boundary, beyond, diagonalBeyond);

        assertEquals(List.of(boundary), router.route(frame(sender, 1000)).recipients());
        assertTrue(router.route(frame(sender, 15)).recipients().isEmpty());
    }

    @Test void excludesSelfAndOtherWorldRegardlessOfDistance() {
        var router = new LiveVoiceRouter(32);
        var sender = session("world", 0, 0, 0);
        var otherWorld = session("nether", 0, 0, 0);
        connect(router, sender, otherWorld);
        assertTrue(router.route(frame(sender, 32)).recipients().isEmpty());
    }

    @Test void mutesAndPermissionsAreCheckedIndependently() {
        var router = new LiveVoiceRouter(32);
        var sender = session("world", 0, 0, 0);
        var listener = session("world", 1, 0, 0);
        connect(router, sender, listener);
        assertEquals(List.of(listener), router.route(frame(sender, 32)).recipients());

        router.update(flags(sender, false, true, false, false));
        assertEquals(LiveVoiceRouter.Denial.SEND_DENIED, router.route(frame(sender, 32)).denial());
        router.update(flags(sender, true, true, true, false));
        assertEquals(LiveVoiceRouter.Denial.SEND_DENIED, router.route(frame(sender, 32)).denial());
        router.update(sender);

        router.update(flags(listener, true, false, false, false));
        assertTrue(router.route(frame(sender, 32)).recipients().isEmpty());
        router.update(flags(listener, true, true, false, true));
        assertTrue(router.route(frame(sender, 32)).recipients().isEmpty());
        // A microphone mute alone does not silence incoming audio.
        var mutedListener = flags(listener, true, true, true, false);
        router.update(mutedListener);
        assertEquals(List.of(mutedListener), router.route(frame(sender, 32)).recipients());
    }

    @Test void reconnectRejectsOldFramesUpdatesDisconnectsAndQueuedRoutes() {
        var router = new LiveVoiceRouter(32);
        var sender = session("world", 0, 0, 0);
        var listener = session("world", 1, 0, 0);
        connect(router, sender, listener);
        var queued = router.route(frame(sender, 32));
        assertTrue(router.canDeliver(queued, listener));

        var newSender = reconnected(sender);
        router.connect(newSender);
        assertEquals(LiveVoiceRouter.Denial.STALE_SESSION, router.route(frame(sender, 32)).denial());
        assertFalse(router.update(sender));
        assertFalse(router.disconnect(sender.playerId(), sender.sessionId()));
        assertFalse(router.canDeliver(queued, listener));
        assertEquals(newSender, router.snapshot().get(sender.playerId()));

        var newRoute = router.route(frame(newSender, 32));
        router.connect(reconnected(listener));
        assertFalse(router.canDeliver(newRoute, listener));
        assertFalse(router.update(listener));
        assertFalse(router.disconnect(listener.playerId(), listener.sessionId()));
    }

    @Test void delayedAudienceCannotGrowOrCrossCurrentPolicy() {
        var router = new LiveVoiceRouter(32);
        var sender = session("world", 0, 0, 0);
        var listener = session("world", 1, 0, 0);
        connect(router, sender, listener);
        var route = router.route(frame(sender, 32));
        var newcomer = session("world", 1, 0, 0);
        router.connect(newcomer);
        assertFalse(router.canDeliver(route, newcomer));

        router.update(at(listener, "world", 33, 0, 0));
        assertFalse(router.canDeliver(route, listener));
        router.update(at(listener, "nether", 1, 0, 0));
        assertFalse(router.canDeliver(route, listener));
        router.update(flags(listener, true, true, false, true));
        assertFalse(router.canDeliver(route, listener));
        router.update(listener);
        router.update(flags(sender, true, true, true, false));
        assertFalse(router.canDeliver(route, listener));
        router.update(sender);
        assertTrue(router.canDeliver(route, listener));
        assertTrue(router.disconnect(listener.playerId(), listener.sessionId()));
        assertFalse(router.canDeliver(route, listener));
    }

    @Test void snapshotsAreImmutableAndRemainStableAfterUpdatesAndClear() {
        var router = new LiveVoiceRouter(32);
        var session = session("world", 0, 0, 0);
        router.connect(session);
        Map<UUID, LiveVoiceSession> old = router.snapshot();
        assertThrows(UnsupportedOperationException.class, old::clear);
        router.update(at(session, "world", 5, 0, 0));
        assertEquals(session, old.get(session.playerId()));
        router.clear();
        assertTrue(router.snapshot().isEmpty());
        assertEquals(1, old.size());
        assertEquals(LiveVoiceRouter.Denial.STALE_SESSION, router.route(frame(session, 32)).denial());
    }

    @Test void concurrentIndependentConnectionsAndUpdatesDoNotLoseState() throws Exception {
        var router = new LiveVoiceRouter(32);
        var executor = Executors.newFixedThreadPool(4);
        var start = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        try {
            for (int i = 0; i < 32; i++) {
                var session = session("world", i, 0, 0);
                tasks.add(executor.submit(() -> {
                    start.await();
                    router.connect(session);
                    for (int j = 0; j < 20; j++) assertTrue(router.update(at(session, "world", j, 0, 0)));
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> task : tasks) task.get(10, TimeUnit.SECONDS);
            assertEquals(32, router.snapshot().size());
            assertTrue(router.snapshot().values().stream().allMatch(session -> session.x() == 19));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test void bulkTickUpdatePreservesOtherPlayersAndIgnoresStaleConnections() {
        var router = new LiveVoiceRouter(32);
        var sender = session("world", 0, 0, 0);
        var listener = session("world", 1, 0, 0);
        var untouched = session("world", 2, 0, 0);
        connect(router, sender, listener, untouched);
        var newListener = reconnected(listener);
        router.connect(newListener);
        var senderMoved = at(sender, "world", 5, 0, 0);
        router.updateAll(List.of(senderMoved, at(listener, "world", 10, 0, 0)));
        assertEquals(Map.of(sender.playerId(), senderMoved, listener.playerId(), newListener,
                untouched.playerId(), untouched), router.snapshot());
        var unchanged = router.snapshot();
        router.updateAll(List.of(senderMoved, newListener, untouched));
        assertSame(unchanged, router.snapshot());
        assertTrue(router.update(senderMoved));
        assertSame(unchanged, router.snapshot());
    }

    @Test void validatesFiniteCoordinatesAndRadii() {
        var session = session("world", 0, 0, 0);
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> at(session, "world", invalid, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> at(session, "world", 0, invalid, 0));
            assertThrows(IllegalArgumentException.class, () -> at(session, "world", 0, 0, invalid));
            assertThrows(IllegalArgumentException.class, () -> new LiveVoiceRouter(invalid));
            assertThrows(IllegalArgumentException.class, () -> frame(session, invalid));
        }
        for (double invalid : new double[]{0, -1}) {
            assertThrows(IllegalArgumentException.class, () -> new LiveVoiceRouter(invalid));
            assertThrows(IllegalArgumentException.class, () -> frame(session, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> at(session, " ", 0, 0, 0));
    }

    @Test void finiteExtremeCoordinatesNeverOverflowIntoAudibleRange() {
        var router = new LiveVoiceRouter(Double.MAX_VALUE);
        var sender = session("world", Double.MAX_VALUE, 0, 0);
        var listener = session("world", -Double.MAX_VALUE, 0, 0);
        connect(router, sender, listener);
        assertTrue(router.route(frame(sender, Double.MAX_VALUE)).recipients().isEmpty());
    }

    @Test void audioIsBoundedAndDefensivelyCopiedAndEndMarkersAreExplicit() {
        var sender = session("world", 0, 0, 0);
        byte[] source = {1, 2, 3};
        var frame = new LiveVoiceFrame(sender.playerId(), sender.sessionId(), 0, 32, source);
        source[0] = 9;
        byte[] exposed = frame.opus();
        exposed[1] = 9;
        assertArrayEquals(new byte[]{1, 2, 3}, frame.opus());
        assertThrows(IllegalArgumentException.class, () -> new LiveVoiceFrame(sender.playerId(), sender.sessionId(),
                -1, 32, source));
        assertThrows(IllegalArgumentException.class, () -> new LiveVoiceFrame(sender.playerId(), sender.sessionId(),
                0, 32, new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new LiveVoiceFrame(sender.playerId(), sender.sessionId(),
                0, 32, new byte[LiveVoiceFrame.MAX_OPUS_BYTES + 1]));
        assertEquals(LiveVoiceFrame.MAX_OPUS_BYTES, new LiveVoiceFrame(sender.playerId(), sender.sessionId(),
                0, 32, new byte[LiveVoiceFrame.MAX_OPUS_BYTES]).opus().length);
        var end = LiveVoiceFrame.end(sender.playerId(), sender.sessionId(), 3, 32);
        assertEquals(LiveVoiceFrame.Kind.END, end.kind());
        assertEquals(0, end.opus().length);
        assertThrows(IllegalArgumentException.class, () -> new LiveVoiceFrame(sender.playerId(), sender.sessionId(),
                0, 32, LiveVoiceFrame.Kind.END, new byte[]{1}));
    }

    @Test void endMarkerUsesSameSessionAndAudienceRestrictionsAsAudio() {
        var router = new LiveVoiceRouter(32);
        var sender = session("world", 0, 0, 0);
        var listener = session("world", 1, 0, 0);
        connect(router, sender, listener);
        var end = LiveVoiceFrame.end(sender.playerId(), sender.sessionId(), 4, 32);
        assertEquals(List.of(listener), router.route(end).recipients());
        router.disconnect(sender.playerId(), sender.sessionId());
        assertEquals(LiveVoiceRouter.Denial.STALE_SESSION, router.route(end).denial());
    }

    private static void connect(LiveVoiceRouter router, LiveVoiceSession... sessions) {
        for (var session : sessions) router.connect(session);
    }

    private static LiveVoiceFrame frame(LiveVoiceSession sender, double distance) {
        return new LiveVoiceFrame(sender.playerId(), sender.sessionId(), 0, distance, new byte[]{1});
    }

    private static LiveVoiceSession session(String world, double x, double y, double z) {
        return new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), world, x, y, z, true, true, false, false);
    }

    private static LiveVoiceSession at(LiveVoiceSession session, String world, double x, double y, double z) {
        return new LiveVoiceSession(session.playerId(), session.sessionId(), world, x, y, z,
                session.canSend(), session.canReceive(), session.muted(), session.deafened());
    }

    private static LiveVoiceSession flags(LiveVoiceSession session, boolean send, boolean receive,
                                          boolean muted, boolean deafened) {
        return new LiveVoiceSession(session.playerId(), session.sessionId(), session.world(),
                session.x(), session.y(), session.z(), send, receive, muted, deafened);
    }

    private static LiveVoiceSession reconnected(LiveVoiceSession session) {
        return new LiveVoiceSession(session.playerId(), UUID.randomUUID(), session.world(),
                session.x(), session.y(), session.z(), session.canSend(), session.canReceive(),
                session.muted(), session.deafened());
    }
}
