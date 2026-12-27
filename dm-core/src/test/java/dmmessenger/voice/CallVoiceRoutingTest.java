package dmmessenger.voice;

import dmmessenger.voice.call.VoiceConversation;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CallVoiceRoutingTest {
    private static LiveVoiceSession player(String world, double x) {
        return new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), world, x, 64, 0, true, true, false, false);
    }
    private static VoiceConversation.Participant member(LiveVoiceSession p, boolean send, boolean receive) {
        return new VoiceConversation.Participant(p.playerId(), p.sessionId(), send, receive);
    }
    private static VoiceConversation call(UUID id, LiveVoiceSession a, LiveVoiceSession b) {
        return new VoiceConversation(id, VoiceConversation.Kind.PRIVATE, 0,
                Map.of(a.playerId(), member(a, true, true), b.playerId(), member(b, true, true)));
    }
    private static LiveVoiceFrame frame(LiveVoiceSession p) {
        return new LiveVoiceFrame(p.playerId(), p.sessionId(), 1, 32, new byte[]{1, 2, 3});
    }

    @Test void acceptedCallIgnoresDistanceButNeverIncludesNearbyOutsiderOrOtherCall() {
        var router = new LiveVoiceRouter(32, true);
        var a = player("overworld", 0); var b = player("nether", 10000);
        var outsider = player("overworld", 1); var other = player("overworld", 2);
        for (var p : List.of(a, b, outsider, other)) router.connect(p);
        router.publishConversations(List.of(call(UUID.randomUUID(), a, b)));
        var route = router.route(frame(a));
        assertEquals(List.of(b), route.recipients());
        assertTrue(router.canDeliver(route, b));
        assertFalse(router.canDeliver(route, outsider));
        assertFalse(router.route(frame(outsider)).recipients().contains(a));
        router.publishConversations(List.of(call(UUID.randomUUID(), a, b), call(UUID.randomUUID(), outsider, other)));
        assertEquals(List.of(b), router.route(frame(a)).recipients());
    }

    @Test void closingOrReopeningSameCallIdInvalidatesAlreadyQueuedPrivateAndProximityAudio() {
        var router = new LiveVoiceRouter(32);
        var a = player("world", 0); var b = player("world", 1);
        router.connect(a); router.connect(b);
        var proximity = router.route(frame(a));
        var call = call(UUID.randomUUID(), a, b);
        router.publishConversations(List.of(call));
        assertFalse(router.canDeliver(proximity, b));
        var privateAudio = router.route(frame(a));
        assertTrue(router.canDeliver(privateAudio, b));
        router.publishConversations(List.of());
        assertFalse(router.canDeliver(privateAudio, b));
        router.publishConversations(List.of(call));
        assertFalse(router.canDeliver(privateAudio, b));
        var current = router.route(frame(a));
        router.publishConversations(List.of(call));
        assertTrue(router.canDeliver(current, b), "Unchanged snapshot does not discard good audio");
    }

    @Test void serverMuteParticipantMuteReceivePermissionAndReconnectAreRechecked() {
        var router = new LiveVoiceRouter(32, true);
        var a = player("world", 0); var b = player("world", 1000);
        router.connect(a); router.connect(b);
        UUID id = UUID.randomUUID(); router.publishConversations(List.of(call(id, a, b)));
        var route = router.route(frame(a));
        router.update(new LiveVoiceSession(a.playerId(), a.sessionId(), "world", 0, 64, 0, true, true, true, false));
        assertFalse(router.canDeliver(route, b));
        router.update(a);
        router.publishConversations(List.of(new VoiceConversation(id, VoiceConversation.Kind.PRIVATE, 0,
                Map.of(a.playerId(), member(a, false, true), b.playerId(), member(b, true, true)))));
        assertEquals(LiveVoiceRouter.Denial.SEND_DENIED, router.route(frame(a)).denial());
        router.publishConversations(List.of(new VoiceConversation(id, VoiceConversation.Kind.PRIVATE, 0,
                Map.of(a.playerId(), member(a, true, true), b.playerId(), member(b, true, false)))));
        assertTrue(router.route(frame(a)).recipients().isEmpty());
        router.publishConversations(List.of(call(id, a, b)));
        var freshB = new LiveVoiceSession(b.playerId(), UUID.randomUUID(), "world", 1000, 64, 0, true, true, false, false);
        router.connect(freshB);
        assertFalse(router.canDeliver(route, b));
        assertTrue(router.route(frame(a)).recipients().isEmpty());
        assertEquals(LiveVoiceRouter.Denial.STALE_SESSION, router.route(frame(freshB)).denial());
    }

    @Test void groupKickAndPolicyPublicationDropQueuedAudioBeforeWorkerDelivery() {
        var hub = new LiveVoiceHub(32, true);
        var a = player("world", 0); var b = player("world", 1000); var c = player("nether", 0);
        Object ownerA = new Object(), ownerB = new Object(), ownerC = new Object();
        var queued = new ArrayList<LiveVoiceHub.Delivery>();
        hub.publishPlayers(List.of(a, b, c));
        hub.register(ownerA, a, "A", UUID.randomUUID(), ignored -> { });
        hub.register(ownerB, b, "B", UUID.randomUUID(), queued::add);
        hub.register(ownerC, c, "C", UUID.randomUUID(), ignored -> { });
        UUID roomId = UUID.randomUUID();
        hub.publishConversations(List.of(new VoiceConversation(roomId, VoiceConversation.Kind.GROUP, 7,
                Map.of(a.playerId(), member(a, true, true), b.playerId(), member(b, true, true), c.playerId(), member(c, true, true)))));
        hub.send(ownerA, frame(a));
        assertEquals(1, queued.size()); assertTrue(hub.canDeliver(ownerB, queued.getFirst()));
        hub.publishConversations(List.of(new VoiceConversation(roomId, VoiceConversation.Kind.GROUP, 7,
                Map.of(a.playerId(), member(a, true, true), c.playerId(), member(c, true, true)))));
        assertFalse(hub.canDeliver(ownerB, queued.getFirst()));
    }

    @Test void crossWorldSettingAndOverlappingMembershipFailClosed() {
        var router = new LiveVoiceRouter(32, false);
        var a = player("world", 0); var b = player("nether", 0); var c = player("world", 1);
        router.connect(a); router.connect(b); router.connect(c);
        var call = call(UUID.randomUUID(), a, b);
        router.publishConversations(List.of(call));
        assertTrue(router.route(frame(a)).recipients().isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> router.publishConversations(List.of(call, call(UUID.randomUUID(), a, c))));
        assertTrue(router.route(frame(a)).recipients().isEmpty(), "Rejected update leaves existing isolation intact");
    }
}
