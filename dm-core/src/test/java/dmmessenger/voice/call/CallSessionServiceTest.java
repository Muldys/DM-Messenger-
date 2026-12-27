package dmmessenger.voice.call;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import static dmmessenger.voice.call.CallSessionService.Code.*;
import static dmmessenger.voice.call.CallSessionService.Role.*;
import static org.junit.jupiter.api.Assertions.*;

class CallSessionServiceTest {
    private final AtomicLong clock = new AtomicLong();
    private final AtomicBoolean permitted = new AtomicBoolean(true);
    private final CallSessionService service = new CallSessionService(clock::get, (caller, target) -> permitted.get());
    private final Map<UUID, CallSessionService.PlayerAccess> players = new LinkedHashMap<>();
    private final Map<Long, CallSessionService.GroupAccess> groups = new HashMap<>();

    @Test void privateChannelJoinsIndependentlyWithoutReservingPeerOrTimingOut() {
        var first = player(); var peer = player(); publish();
        var joined = service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId());
        assertEquals(OK, joined.code());
        UUID id = joined.conversationId();
        assertEquals(Set.of(first.playerId()), service.snapshot().get(id).participants().keySet());
        assertTrue(service.snapshotInvitations().isEmpty());
        assertEquals(peer.playerId(), service.privatePeer(id, first.playerId()));
        clock.addAndGet(300_000_000_000L); publish();
        assertEquals(id, service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId());
        assertEquals(id, service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId()).conversationId());
        assertEquals(Set.of(first.playerId(), peer.playerId()), service.snapshot().get(id).participants().keySet());
        assertEquals(first.playerId(), service.privatePeer(id, peer.playerId()));
    }

    @Test void waitingForBusyPeerDoesNotMoveOrReserveThemAndThirdPlayerCannotEavesdrop() {
        var first = player(); var peer = player(); var third = player(); publish();
        UUID other = service.joinPrivate(peer.playerId(), peer.sessionId(), third.playerId()).conversationId();
        UUID id = service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId();
        assertNotNull(id); assertNotEquals(id, other);
        assertEquals(BUSY, service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId()).code());
        assertEquals(Set.of(first.playerId()), service.snapshot().get(id).participants().keySet());
        assertEquals(Set.of(peer.playerId()), service.snapshot().get(other).participants().keySet());
        UUID outsiderChannel = service.joinPrivate(third.playerId(), third.sessionId(), first.playerId()).conversationId();
        assertNotEquals(id, outsiderChannel);
        assertEquals(Set.of(third.playerId()), service.snapshot().get(outsiderChannel).participants().keySet());
        assertEquals(FORBIDDEN, service.end(third.playerId(), third.sessionId(), id).code());
        assertNull(service.privatePeer(id, third.playerId()));
        assertEquals(OK, service.end(peer.playerId(), peer.sessionId(), other).code());
        assertEquals(id, service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId()).conversationId());
        assertEquals(Set.of(first.playerId(), peer.playerId()), service.snapshot().get(id).participants().keySet());
    }

    @Test void privateLeaveKeepsOtherParticipantWaitingAndLastLeaveClosesChannel() {
        var first = player(); var peer = player(); publish();
        UUID id = service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId();
        service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId());
        assertEquals(OK, service.end(first.playerId(), first.sessionId(), id).code());
        assertEquals(Set.of(peer.playerId()), service.snapshot().get(id).participants().keySet());
        clock.addAndGet(300_000_000_000L); publish();
        assertTrue(service.snapshot().containsKey(id));
        assertEquals(id, service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId());
        service.leave(peer.playerId(), peer.sessionId());
        assertEquals(Set.of(first.playerId()), service.snapshot().get(id).participants().keySet());
        service.leave(first.playerId(), first.sessionId());
        assertTrue(service.snapshot().isEmpty());
        assertNotEquals(id, service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId());
    }

    @Test void disconnectedPeerDoesNotEndWaitingChannelAndReconnectRequiresOwnFreshJoin() {
        var first = player(); var peer = player(); publish();
        UUID id = service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId();
        service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId());
        service.disconnect(peer.playerId(), peer.sessionId()); players.remove(peer.playerId()); publish();
        assertEquals(Set.of(first.playerId()), service.snapshot().get(id).participants().keySet());
        var fresh = new CallSessionService.PlayerAccess(peer.playerId(), UUID.randomUUID(), true, true, true, true, false, false);
        players.put(fresh.playerId(), fresh); publish();
        assertEquals(Set.of(first.playerId()), service.snapshot().get(id).participants().keySet());
        assertEquals(STALE_SESSION, service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId()).code());
        assertEquals(id, service.joinPrivate(fresh.playerId(), fresh.sessionId(), first.playerId()).conversationId());
        service.disconnect(peer.playerId(), peer.sessionId());
        assertEquals(2, service.snapshot().get(id).participants().size());
    }

    @Test void unreadyPeerDoesNotPreventWaitingButCannotJoinUntilOwnEndpointIsReady() {
        var first = player(); var peer = player();
        players.put(peer.playerId(), new CallSessionService.PlayerAccess(peer.playerId(), peer.sessionId(), false, true, true, true, false, false)); publish();
        UUID id = service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).conversationId();
        assertNotNull(id);
        assertEquals(UNAVAILABLE, service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId()).code());
        assertEquals(Set.of(first.playerId()), service.snapshot().get(id).participants().keySet());
        players.put(peer.playerId(), peer); publish();
        assertEquals(id, service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId()).conversationId());
    }

    @Test void ignorePolicyRevokesSoloAndJoinedPrivateChannelsAndStaleOrSelfJoinsFail() {
        var first = player(); var peer = player(); publish();
        assertEquals(INVALID_TARGET, service.joinPrivate(first.playerId(), first.sessionId(), first.playerId()).code());
        assertEquals(STALE_SESSION, service.joinPrivate(first.playerId(), UUID.randomUUID(), peer.playerId()).code());
        service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId());
        permitted.set(false); publish();
        assertTrue(service.snapshot().isEmpty());
        assertEquals(FORBIDDEN, service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId()).code());
        permitted.set(true); publish();
        service.joinPrivate(first.playerId(), first.sessionId(), peer.playerId());
        service.joinPrivate(peer.playerId(), peer.sessionId(), first.playerId());
        permitted.set(false); publish();
        assertTrue(service.snapshot().isEmpty());
    }

    @Test void invitationReservesBothPlayersButNeverPublishesRoutingBeforeTargetAccepts() {
        var caller = player(); var target = player(); var outsider = player(); publish();
        var result = service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        assertEquals(OK, result.code());
        assertTrue(service.snapshot().isEmpty());
        assertEquals(1, service.snapshotInvitations().size());
        assertEquals(BUSY, service.invite(outsider.playerId(), outsider.sessionId(), target.playerId()).code());
        assertEquals(FORBIDDEN, service.accept(caller.playerId(), caller.sessionId(), result.conversationId()).code());
        assertEquals(FORBIDDEN, service.accept(outsider.playerId(), outsider.sessionId(), result.conversationId()).code());
        assertEquals(OK, service.accept(target.playerId(), target.sessionId(), result.conversationId()).code());
        assertTrue(service.snapshotInvitations().isEmpty());
        var call = service.snapshot().get(result.conversationId());
        assertEquals(VoiceConversation.Kind.PRIVATE, call.kind());
        assertEquals(Set.of(caller.playerId(), target.playerId()), call.participants().keySet());
        assertEquals(caller.sessionId(), call.participants().get(caller.playerId()).sessionId());
    }

    @Test void declineCooldownAndTimeoutReleaseBusyReservationsAndFreshCallGetsNewIdentity() {
        var caller = player(); var target = player(); publish();
        var first = service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        assertEquals(OK, service.decline(target.playerId(), target.sessionId(), first.conversationId()).code());
        assertEquals(THROTTLED, service.invite(caller.playerId(), caller.sessionId(), target.playerId()).code());
        clock.set(3_000_000_000L);
        var second = service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        assertEquals(OK, second.code()); assertNotEquals(first.conversationId(), second.conversationId());
        clock.addAndGet(30_000_000_000L);
        assertTrue(service.snapshotInvitations().isEmpty());
        assertEquals(NOT_FOUND, service.accept(target.playerId(), target.sessionId(), second.conversationId()).code());
        var third = service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        assertEquals(OK, third.code()); assertNotEquals(second.conversationId(), third.conversationId());
    }

    @Test void changedIgnoreOrPreferenceRevokesPendingAndActivePrivateCalls() {
        var caller = player(); var target = player(); publish();
        permitted.set(false);
        assertEquals(FORBIDDEN, service.invite(caller.playerId(), caller.sessionId(), target.playerId()).code());
        permitted.set(true); clock.set(3_000_000_000L);
        var invitation = service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        permitted.set(false); publish();
        assertTrue(service.snapshotInvitations().isEmpty());
        assertNotEquals(OK, service.accept(target.playerId(), target.sessionId(), invitation.conversationId()).code());
        permitted.set(true); clock.addAndGet(3_000_000_000L);
        activeCall(caller, target);
        permitted.set(false); publish();
        assertTrue(service.snapshot().isEmpty());
    }

    @Test void reconnectRejectsOldActionsAndDisconnectCannotCloseNewSessionCall() {
        var old = player(); var target = player(); publish();
        var oldCall = activeCall(old, target);
        var fresh = new CallSessionService.PlayerAccess(old.playerId(), UUID.randomUUID(), true, true, true, true, false, false);
        players.put(fresh.playerId(), fresh); publish();
        assertTrue(service.snapshot().isEmpty());
        assertEquals(STALE_SESSION, service.end(old.playerId(), old.sessionId(), oldCall).code());
        clock.addAndGet(3_000_000_000L);
        var newCall = activeCall(fresh, target);
        assertNotEquals(oldCall, newCall);
        service.disconnect(old.playerId(), old.sessionId());
        assertTrue(service.snapshot().containsKey(newCall));
        service.disconnect(fresh.playerId(), fresh.sessionId());
        assertTrue(service.snapshot().isEmpty());
    }

    @Test void serverMuteAndSendReceiveFlagsChangeRoutingWithoutEndingTheCall() {
        var caller = player(); var target = player(); publish();
        UUID id = activeCall(caller, target);
        players.put(caller.playerId(), new CallSessionService.PlayerAccess(caller.playerId(), caller.sessionId(),
                true, true, true, true, true, false));
        players.put(target.playerId(), new CallSessionService.PlayerAccess(target.playerId(), target.sessionId(),
                true, true, false, true, false, true)); publish();
        var snapshot = service.snapshot().get(id);
        assertFalse(snapshot.participants().get(caller.playerId()).canSend());
        assertTrue(snapshot.participants().get(caller.playerId()).canReceive());
        assertFalse(snapshot.participants().get(target.playerId()).canSend());
        assertFalse(snapshot.participants().get(target.playerId()).canReceive());
        players.put(target.playerId(), new CallSessionService.PlayerAccess(target.playerId(), target.sessionId(),
                true, false, true, true, false, false)); publish();
        assertTrue(service.snapshot().isEmpty(), "Call permission revocation ends the call");
    }

    @Test void voiceReadinessAndGameDisconnectRevokePendingAndRoomParticipation() {
        var caller = player(); var target = player(); publish();
        service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        players.put(target.playerId(), new CallSessionService.PlayerAccess(target.playerId(), target.sessionId(),
                false, true, true, true, false, false)); publish();
        assertTrue(service.snapshotInvitations().isEmpty());
        group(1, Map.of(caller.playerId(), OWNER, target.playerId(), MEMBER)); publish();
        var room = service.joinGroup(caller.playerId(), caller.sessionId(), 1);
        assertEquals(OK, room.code());
        assertEquals(UNAVAILABLE, service.joinGroup(target.playerId(), target.sessionId(), 1).code());
        players.remove(caller.playerId()); publish();
        assertTrue(service.snapshot().isEmpty());
    }

    @Test void groupMembershipRemovalAndDisabledRoomImmediatelyRemoveAuthorizedRecipients() {
        var owner = player(); var member = player(); group(1, Map.of(owner.playerId(), OWNER, member.playerId(), MEMBER)); publish();
        var result = service.joinGroup(owner.playerId(), owner.sessionId(), 1);
        assertEquals(result.conversationId(), service.joinGroup(member.playerId(), member.sessionId(), 1).conversationId());
        group(1, Map.of(owner.playerId(), OWNER)); publish();
        assertEquals(Set.of(owner.playerId()), service.snapshot().get(result.conversationId()).participants().keySet());
        assertEquals(FORBIDDEN, service.joinGroup(member.playerId(), member.sessionId(), 1).code());
        groups.put(1L, new CallSessionService.GroupAccess(1, false, Map.of(owner.playerId(), OWNER))); publish();
        assertTrue(service.snapshot().isEmpty());
        assertEquals(OK, service.invite(owner.playerId(), owner.sessionId(), member.playerId()).code());
    }

    @Test void roomModerationRequiresJoinedCurrentMemberAndStrictlyLowerRole() {
        var owner = player(); var moderator = player(); var otherMod = player(); var member = player();
        group(1, Map.of(owner.playerId(), OWNER, moderator.playerId(), MODERATOR, otherMod.playerId(), MODERATOR, member.playerId(), MEMBER)); publish();
        UUID id = service.joinGroup(owner.playerId(), owner.sessionId(), 1).conversationId();
        for (var player : List.of(moderator, otherMod, member)) service.joinGroup(player.playerId(), player.sessionId(), 1);
        assertEquals(FORBIDDEN, service.kick(moderator.playerId(), moderator.sessionId(), 1, owner.playerId()).code());
        assertEquals(FORBIDDEN, service.muteGroup(moderator.playerId(), moderator.sessionId(), 1, otherMod.playerId(), true).code());
        assertEquals(FORBIDDEN, service.kick(member.playerId(), member.sessionId(), 1, moderator.playerId()).code());
        assertEquals(OK, service.muteGroup(moderator.playerId(), moderator.sessionId(), 1, member.playerId(), true).code());
        assertFalse(service.snapshot().get(id).participants().get(member.playerId()).canSend());
        assertTrue(service.snapshot().get(id).participants().get(member.playerId()).canReceive());
        assertEquals(OK, service.kick(owner.playerId(), owner.sessionId(), 1, otherMod.playerId()).code());
        assertFalse(service.snapshot().get(id).participants().containsKey(otherMod.playerId()));
        service.leave(moderator.playerId(), moderator.sessionId());
        assertEquals(FORBIDDEN, service.kick(moderator.playerId(), moderator.sessionId(), 1, member.playerId()).code());
    }

    @Test void moderatorDemotionOrTargetPromotionRevokesModerationAndStaleMuteAuthority() {
        var owner = player(); var moderator = player(); var member = player();
        group(1, Map.of(owner.playerId(), OWNER, moderator.playerId(), MODERATOR, member.playerId(), MEMBER)); publish();
        UUID id = service.joinGroup(owner.playerId(), owner.sessionId(), 1).conversationId();
        service.joinGroup(moderator.playerId(), moderator.sessionId(), 1); service.joinGroup(member.playerId(), member.sessionId(), 1);
        service.muteGroup(moderator.playerId(), moderator.sessionId(), 1, member.playerId(), true);
        group(1, Map.of(owner.playerId(), OWNER, moderator.playerId(), MEMBER, member.playerId(), MEMBER)); publish();
        assertTrue(service.snapshot().get(id).participants().get(member.playerId()).canSend());
        assertEquals(FORBIDDEN, service.kick(moderator.playerId(), moderator.sessionId(), 1, member.playerId()).code());
        group(1, Map.of(owner.playerId(), OWNER, moderator.playerId(), MODERATOR, member.playerId(), MEMBER)); publish();
        service.muteGroup(moderator.playerId(), moderator.sessionId(), 1, member.playerId(), true);
        group(1, Map.of(owner.playerId(), OWNER, moderator.playerId(), MODERATOR, member.playerId(), MODERATOR)); publish();
        assertTrue(service.snapshot().get(id).participants().get(member.playerId()).canSend());
    }

    @Test void oneActiveModeAndRoomLimitsAreEnforcedAndAnEmptyRoomGetsFreshIdentity() {
        var owner = player(); var member = player(); var stranger = player();
        var small = new CallSessionService(clock::get, (a, b) -> true, new CallSessionService.Limits(1, 1, 4, 100, 10));
        group(1, Map.of(owner.playerId(), OWNER, member.playerId(), MEMBER));
        small.publish(players.values(), groups.values());
        var room = small.joinGroup(owner.playerId(), owner.sessionId(), 1);
        assertEquals(FULL, small.joinGroup(member.playerId(), member.sessionId(), 1).code());
        assertEquals(BUSY, small.invite(owner.playerId(), owner.sessionId(), stranger.playerId()).code());
        assertEquals(FULL, small.invite(member.playerId(), member.sessionId(), stranger.playerId()).code());
        assertEquals(OK, small.leave(owner.playerId(), owner.sessionId()).code());
        var second = small.joinGroup(owner.playerId(), owner.sessionId(), 1);
        assertNotEquals(room.conversationId(), second.conversationId());
    }

    @Test void cooldownTrackingIsBoundedAndAuthorizerFailureDeniesWithoutPublishingAudio() {
        var alice = player(); var bob = player(); var carol = player();
        var bounded = new CallSessionService(clock::get, (a, b) -> false, new CallSessionService.Limits(8, 8, 1, 100, 10));
        bounded.publish(players.values(), List.of());
        assertEquals(FORBIDDEN, bounded.invite(alice.playerId(), alice.sessionId(), bob.playerId()).code());
        assertEquals(FULL, bounded.invite(carol.playerId(), carol.sessionId(), bob.playerId()).code());
        bounded.disconnect(alice.playerId(), alice.sessionId());
        assertEquals(FORBIDDEN, bounded.invite(carol.playerId(), carol.sessionId(), bob.playerId()).code());
        var failing = new CallSessionService(clock::get, (a, b) -> { throw new IllegalStateException("Policy unavailable"); });
        failing.publish(players.values(), List.of());
        assertEquals(FORBIDDEN, failing.invite(alice.playerId(), alice.sessionId(), bob.playerId()).code());
        assertTrue(failing.snapshot().isEmpty());
    }

    @Test void snapshotsAreImmutableAndRejectMalformedConversationMembership() {
        var alice = player(); var bob = player(); publish();
        var id = activeCall(alice, bob); var snapshot = service.snapshot();
        assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.get(id).participants().clear());
        assertThrows(IllegalArgumentException.class, () -> new VoiceConversation(UUID.randomUUID(), VoiceConversation.Kind.PRIVATE, 0,
                Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new VoiceConversation(UUID.randomUUID(), VoiceConversation.Kind.GROUP, 1,
                Map.of(alice.playerId(), new VoiceConversation.Participant(bob.playerId(), bob.sessionId(), true, true))));
        service.end(alice.playerId(), alice.sessionId(), id);
        assertEquals(2, snapshot.get(id).participants().size(), "An old immutable snapshot is not mutated in place");
    }

    private CallSessionService.PlayerAccess player() {
        var access = new CallSessionService.PlayerAccess(UUID.randomUUID(), UUID.randomUUID(), true, true, true, true, false, false);
        players.put(access.playerId(), access); return access;
    }
    private void group(long id, Map<UUID, CallSessionService.Role> roles) { groups.put(id, new CallSessionService.GroupAccess(id, true, roles)); }
    private void publish() { service.publish(players.values(), groups.values()); }
    private UUID activeCall(CallSessionService.PlayerAccess caller, CallSessionService.PlayerAccess target) {
        var result = service.invite(caller.playerId(), caller.sessionId(), target.playerId());
        assertEquals(OK, result.code());
        assertEquals(OK, service.accept(target.playerId(), target.sessionId(), result.conversationId()).code());
        return result.conversationId();
    }
}
