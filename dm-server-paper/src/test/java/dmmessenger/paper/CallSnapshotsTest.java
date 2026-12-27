package dmmessenger.paper;

import dmmessenger.protocol.CallMessages;
import dmmessenger.voice.call.CallSessionService;
import dmmessenger.voice.call.VoiceConversation;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CallSnapshotsTest {
    private final UUID first = new UUID(0, 1), second = new UUID(0, 2), outsider = new UUID(0, 3);
    private final UUID firstSession = UUID.randomUUID(), secondSession = UUID.randomUUID();
    private final UUID conversation = UUID.randomUUID(), epoch = UUID.randomUUID();

    @Test void privateCallOnlyRevealsParticipantsToTheirCurrentGameSessions() {
        var active = Map.of(conversation, call(VoiceConversation.Kind.PRIVATE, 0));
        var view = snapshot(first, firstSession, active, Map.of(), true, "BUSY");
        assertEquals(CallMessages.State.ACTIVE, view.state());
        assertEquals(conversation, view.conversationId());
        assertEquals(epoch, view.audioScopeId());
        assertEquals("BUSY", view.reason(), "Errors retain the existing audio scope");
        assertEquals(2, view.participants().size());
        assertEquals(second, view.privatePeerId());
        assertEquals(CallMessages.State.IDLE, snapshot(outsider, UUID.randomUUID(), active, Map.of(), true, "").state());
        assertEquals(CallMessages.State.IDLE, snapshot(first, UUID.randomUUID(), active, Map.of(), true, "").state());
    }

    @Test void roomProjectionUsesEffectiveModerationAndLocalVoiceRightsAndDedicatedScope() {
        var view = snapshot(first, firstSession, Map.of(conversation, call(VoiceConversation.Kind.GROUP, 17)), Map.of(), false, "");
        assertEquals(CallMessages.State.ROOM, view.state());
        assertEquals(17, view.groupId());
        assertFalse(view.callsAllowed(), "Incoming call preference is independent of an existing room");
        assertEquals(epoch, view.audioScopeId());
        assertNull(view.privatePeerId());
        var owner = view.participants().stream().filter(p -> p.playerId().equals(first)).findFirst().orElseThrow();
        var member = view.participants().stream().filter(p -> p.playerId().equals(second)).findFirst().orElseThrow();
        assertEquals(CallMessages.Role.OWNER, owner.role());
        assertTrue(owner.muted());
        assertFalse(owner.deafened());
        assertFalse(member.muted());
        assertTrue(member.deafened());
    }

    @Test void invitationsAreAddressedOnlyToBothExactSessionsAndDoNotExposeAudioEpoch() {
        var invitation = new CallSessionService.Invitation(conversation, first, firstSession, second, secondSession, 0, 30);
        var pending = Map.of(conversation, invitation);
        var outgoing = snapshot(first, firstSession, Map.of(), pending, true, "");
        var incoming = snapshot(second, secondSession, Map.of(), pending, true, "");
        assertEquals(CallMessages.State.OUTGOING, outgoing.state());
        assertEquals(CallMessages.State.INCOMING, incoming.state());
        assertNull(incoming.audioScopeId());
        assertEquals(2, incoming.participants().size());
        assertEquals(CallMessages.State.IDLE, snapshot(first, UUID.randomUUID(), Map.of(), pending, true, "").state());
        assertEquals(CallMessages.State.IDLE, snapshot(outsider, UUID.randomUUID(), Map.of(), pending, true, "").state());
    }

    @Test void invitationWithMissingAuthorityDoesNotRevealPartialParticipantList() {
        var invitation = new CallSessionService.Invitation(conversation, first, firstSession, second, secondSession, 0, 30);
        var view = CallSnapshots.forPlayer(first, firstSession, Map.of(), Map.of(conversation, invitation), Map.of(),
                UUID::toString, (group, id) -> CallMessages.Role.MEMBER, id -> epoch, true, "");
        assertEquals(CallMessages.State.IDLE, view.state());
        assertEquals("UNAVAILABLE", view.reason());
        assertTrue(view.participants().isEmpty());
    }

    @Test void conversationWithoutPublishedAudioScopeFailsClosed() {
        var view = CallSnapshots.forPlayer(first, firstSession,
                Map.of(conversation, call(VoiceConversation.Kind.PRIVATE, 0)), Map.of(), Map.of(), UUID::toString,
                (group, id) -> CallMessages.Role.MEMBER, id -> null, true, "");
        assertEquals(CallMessages.State.IDLE, view.state());
        assertEquals("UNAVAILABLE", view.reason());
        assertNull(view.audioScopeId());
        assertTrue(view.participants().isEmpty());
    }

    @Test void waitingPrivateChannelOnlyPublishesTheJoinedViewerAndPreservesAbsentPeerMetadata() {
        var call = new VoiceConversation(conversation, VoiceConversation.Kind.PRIVATE, 0,
                Map.of(first, new VoiceConversation.Participant(first, firstSession, true, true)));
        var active = Map.of(conversation, call);
        var waiting = CallSnapshots.forPlayer(first, firstSession, active, Map.of(), Map.of(), UUID::toString,
                (group, id) -> CallMessages.Role.MEMBER, id -> epoch, (id, viewer) -> second, true, "");
        assertEquals(CallMessages.State.ACTIVE, waiting.state());
        assertEquals(second, waiting.privatePeerId());
        assertEquals(List.of(first), waiting.participants().stream().map(CallMessages.Participant::playerId).toList());
        assertEquals(epoch, waiting.audioScopeId());
        var peerView = CallSnapshots.forPlayer(second, secondSession, active, Map.of(), Map.of(), UUID::toString,
                (group, id) -> CallMessages.Role.MEMBER, id -> epoch, (id, viewer) -> first, true, "");
        assertEquals(CallMessages.State.IDLE, peerView.state());
        assertNull(peerView.privatePeerId());
        assertNull(peerView.audioScopeId());
        assertTrue(peerView.participants().isEmpty());
    }

    @Test void sharedChannelSnapshotOnlyRevealsItsActualMembersAndCarriesExactChannelAndScope() {
        for (String key : List.of("general", "admin")) {
            var call = new VoiceConversation(conversation, VoiceConversation.Kind.CHANNEL, 0,
                    Map.of(first, new VoiceConversation.Participant(first, firstSession, false, true),
                            second, new VoiceConversation.Participant(second, secondSession, true, false)), key);
            var active = Map.of(conversation, call);
            var joined = snapshot(first, firstSession, active, Map.of(), true, "");
            assertEquals(CallMessages.State.CHANNEL, joined.state());
            assertEquals(key, joined.channelKey()); assertEquals(epoch, joined.audioScopeId());
            assertNull(joined.privatePeerId()); assertEquals(0, joined.groupId());
            assertEquals(2, joined.participants().size());
            assertTrue(joined.participants().stream().filter(p -> p.playerId().equals(first)).findFirst().orElseThrow().muted());
            assertTrue(joined.participants().stream().filter(p -> p.playerId().equals(second)).findFirst().orElseThrow().deafened());
            var other = snapshot(outsider, UUID.randomUUID(), active, Map.of(), true, "");
            assertEquals(CallMessages.State.IDLE, other.state());
            assertTrue(other.channelKey().isEmpty()); assertNull(other.audioScopeId()); assertTrue(other.participants().isEmpty());
            assertEquals(CallMessages.State.IDLE, snapshot(first, UUID.randomUUID(), active, Map.of(), true, "").state());
        }
    }

    private VoiceConversation call(VoiceConversation.Kind kind, long group) {
        return new VoiceConversation(conversation, kind, group, Map.of(
                first, new VoiceConversation.Participant(first, firstSession, false, true),
                second, new VoiceConversation.Participant(second, secondSession, true, false)));
    }

    private CallMessages.CallSnapshot snapshot(UUID viewer, UUID session, Map<UUID, VoiceConversation> active,
            Map<UUID, CallSessionService.Invitation> invitations, boolean enabled, String reason) {
        return CallSnapshots.forPlayer(viewer, session, active, invitations, Map.of(
                        first, new CallSessionService.PlayerAccess(first, firstSession, true, true, true, true, false, false),
                        second, new CallSessionService.PlayerAccess(second, secondSession, true, true, true, true, false, false)),
                UUID::toString, (group, id) -> id.equals(first) ? CallMessages.Role.OWNER : CallMessages.Role.MEMBER,
                id -> epoch, enabled, reason);
    }
}
