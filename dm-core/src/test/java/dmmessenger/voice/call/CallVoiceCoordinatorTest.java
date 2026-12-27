package dmmessenger.voice.call;

import dmmessenger.voice.LiveVoiceFrame;
import dmmessenger.voice.LiveVoiceHub;
import dmmessenger.voice.LiveVoiceSession;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class CallVoiceCoordinatorTest {
    private final LiveVoiceHub hub = new LiveVoiceHub(32, true);
    private final AtomicBoolean allowed = new AtomicBoolean(true);
    private final AtomicLong clock = new AtomicLong();
    private final CallVoiceCoordinator calls = new CallVoiceCoordinator(hub, clock::get, (a, b) -> allowed.get());
    private final LiveVoiceSession a = player(0), b = player(1), outsider = player(2);
    private final Object ownerA = new Object(), ownerB = new Object(), ownerOut = new Object();
    private final List<LiveVoiceHub.Delivery> toB = new ArrayList<>(), toOut = new ArrayList<>();

    private void setup(List<CallSessionService.GroupAccess> groups) {
        hub.publishPlayers(List.of(a, b, outsider));
        hub.register(ownerA, a, "A", UUID.randomUUID(), ignored -> { });
        hub.register(ownerB, b, "B", UUID.randomUUID(), toB::add);
        hub.register(ownerOut, outsider, "Out", UUID.randomUUID(), toOut::add);
        calls.publish(List.of(access(a), access(b), access(outsider)), groups);
    }
    @Test void acceptAndEndChangeTheRealHubWithoutAnExtraAdapterPublicationStep() {
        setup(List.of());
        hub.send(ownerA, frame(a));
        var oldPublic = toOut.getFirst(); toB.clear(); toOut.clear();
        UUID id = calls.invite(a.playerId(), a.sessionId(), b.playerId()).conversationId();
        assertTrue(calls.snapshot().isEmpty());
        assertEquals(CallSessionService.Code.OK, calls.accept(b.playerId(), b.sessionId(), id).code());
        assertFalse(hub.canDeliver(ownerOut, oldPublic));
        hub.send(ownerA, frame(a));
        assertEquals(1, toB.size()); assertTrue(toOut.isEmpty());
        var queuedPrivate = toB.getFirst();
        assertEquals(CallSessionService.Code.OK, calls.end(a.playerId(), a.sessionId(), id).code());
        assertFalse(hub.canDeliver(ownerB, queuedPrivate));
        toB.clear(); hub.send(ownerA, frame(a));
        assertEquals(1, toB.size()); assertEquals(1, toOut.size());
    }
    @Test void independentPrivateJoinsRouteOnlyActualMembersAndLeaveKeepsOtherWaiting() {
        setup(List.of());
        UUID id = calls.joinPrivate(a.playerId(), a.sessionId(), b.playerId()).conversationId();
        UUID waitingScope = hub.audioScope(id);
        assertNotNull(waitingScope);
        assertNull(hub.audioScopeForPlayer(b.playerId(), b.sessionId()));
        assertEquals(0, hub.send(ownerA, frame(a)));
        assertTrue(toB.isEmpty()); assertTrue(toOut.isEmpty());
        assertEquals(id, calls.joinPrivate(b.playerId(), b.sessionId(), a.playerId()).conversationId());
        assertNotEquals(waitingScope, hub.audioScope(id));
        hub.send(ownerA, frame(a));
        assertEquals(1, toB.size()); assertTrue(toOut.isEmpty());
        var queued = toB.getFirst();
        assertEquals(CallSessionService.Code.OK, calls.end(b.playerId(), b.sessionId(), id).code());
        assertFalse(hub.canDeliver(ownerB, queued));
        assertEquals(1, calls.snapshot().get(id).participants().size());
        assertNotNull(hub.audioScopeForPlayer(a.playerId(), a.sessionId()));
        assertNull(hub.audioScopeForPlayer(b.playerId(), b.sessionId()));
        assertEquals(0, hub.send(ownerA, frame(a)));
    }
    @Test void changedIgnoreIsAppliedToQueuedPrivateAudioOnTickWithoutAnotherUserAction() {
        setup(List.of());
        UUID id = calls.invite(a.playerId(), a.sessionId(), b.playerId()).conversationId();
        calls.accept(b.playerId(), b.sessionId(), id); hub.send(ownerA, frame(a));
        var queued = toB.getFirst(); assertTrue(hub.canDeliver(ownerB, queued));
        allowed.set(false); calls.tick();
        assertFalse(hub.canDeliver(ownerB, queued)); assertTrue(calls.snapshot().isEmpty());
    }
    @Test void groupKickAndMuteImmediatelyRevokeQueuedSoundAndDoNotExposeItToOutsiders() {
        setup(List.of(new CallSessionService.GroupAccess(7, true, Map.of(
                a.playerId(), CallSessionService.Role.OWNER, b.playerId(), CallSessionService.Role.MEMBER))));
        calls.joinGroup(a.playerId(), a.sessionId(), 7); calls.joinGroup(b.playerId(), b.sessionId(), 7);
        hub.send(ownerA, frame(a)); var queued = toB.getFirst();
        calls.kick(a.playerId(), a.sessionId(), 7, b.playerId());
        assertFalse(hub.canDeliver(ownerB, queued)); assertTrue(toOut.isEmpty());
        calls.joinGroup(b.playerId(), b.sessionId(), 7); toB.clear();
        calls.muteGroup(a.playerId(), a.sessionId(), 7, b.playerId(), true);
        assertEquals(0, hub.send(ownerB, frame(b)));
        assertTrue(toOut.isEmpty());
    }
    @Test void sharedChannelsExcludeProximityAndEachOtherAndRightsRevokeQueuedAudioImmediately() {
        setup(List.of());
        var general = new CallSessionService.ChannelAccess("general", Map.of(
                a.playerId(), new CallSessionService.ChannelPermissions(true, true),
                b.playerId(), new CallSessionService.ChannelPermissions(true, true)));
        var admin = new CallSessionService.ChannelAccess("admin", Map.of(
                outsider.playerId(), new CallSessionService.ChannelPermissions(true, true)));
        var far = new LiveVoiceSession(b.playerId(), b.sessionId(), "nether", 100_000, 64, 0, true, true, false, false);
        hub.publishPlayers(List.of(a, far, outsider));
        calls.publish(List.of(access(a), access(far), access(outsider)), List.of(), List.of(general, admin));
        UUID id = calls.joinChannel(a.playerId(), a.sessionId(), "general").conversationId();
        assertEquals(0, hub.send(ownerA, frame(a)), "An unjoined online reader cannot listen");
        calls.joinChannel(b.playerId(), b.sessionId(), "general");
        calls.joinChannel(outsider.playerId(), outsider.sessionId(), "admin");
        assertEquals(1, hub.send(ownerA, frame(a)), "Shared channels ignore distance and cross worlds");
        assertEquals(1, toB.size()); assertTrue(toOut.isEmpty());
        assertEquals(0, hub.send(ownerOut, frame(outsider)), "Moderation never reaches general listeners");
        var queued = toB.getFirst(); UUID epoch = hub.audioScope(id);
        var sendOnly = new CallSessionService.ChannelAccess("general", Map.of(
                a.playerId(), new CallSessionService.ChannelPermissions(true, true),
                b.playerId(), new CallSessionService.ChannelPermissions(true, false)));
        calls.publish(List.of(access(a), access(far), access(outsider)), List.of(), List.of(sendOnly, admin));
        assertNotEquals(epoch, hub.audioScope(id));
        assertFalse(hub.canDeliver(ownerB, queued));
        assertEquals(0, hub.send(ownerA, frame(a)));
        assertEquals(1, hub.send(ownerB, frame(b)), "Losing read keeps only separately granted send");
        calls.publish(List.of(access(a), access(far), access(outsider)), List.of(), List.of(
                new CallSessionService.ChannelAccess("general", Map.of(a.playerId(), new CallSessionService.ChannelPermissions(true, true))), admin));
        assertEquals(1, calls.snapshot().get(id).participants().size());
        assertNull(hub.audioScopeForPlayer(b.playerId(), b.sessionId()));
        assertEquals(0, hub.send(ownerA, frame(a)));
        assertTrue(toOut.isEmpty());
    }
    private static LiveVoiceSession player(double x) {
        return new LiveVoiceSession(UUID.randomUUID(), UUID.randomUUID(), "world", x, 64, 0, true, true, false, false);
    }
    private static CallSessionService.PlayerAccess access(LiveVoiceSession p) {
        return new CallSessionService.PlayerAccess(p.playerId(), p.sessionId(), true, true, true, true, false, false);
    }
    private static LiveVoiceFrame frame(LiveVoiceSession p) {
        return new LiveVoiceFrame(p.playerId(), p.sessionId(), 1, 32, new byte[]{1, 2, 3});
    }
}
