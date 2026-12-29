package dmmessenger.paper;

import dmmessenger.protocol.CallMessages;
import dmmessenger.voice.call.CallSessionService;
import dmmessenger.voice.call.VoiceConversation;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Projects complete server state to exactly one current player's authorized call view. */
final class CallSnapshots {
    private CallSnapshots() { }
    static CallMessages.CallSnapshot forPlayer(UUID viewer, UUID session,
            Map<UUID, VoiceConversation> active, Map<UUID, CallSessionService.Invitation> invitations,
            Map<UUID, CallSessionService.PlayerAccess> players, Function<UUID, String> names,
            BiFunction<Long, UUID, CallMessages.Role> roles, Function<UUID, UUID> scopes,
            boolean callsAllowed, String reason) {
        return forPlayer(viewer, session, active, invitations, players, names, roles, scopes,
                (conversation, player) -> {
                    var call = active.get(conversation);
                    return call == null ? null : call.participants().keySet().stream().filter(id -> !id.equals(player)).findFirst().orElse(null);
                }, callsAllowed, reason);
    }
    static CallMessages.CallSnapshot forPlayer(UUID viewer, UUID session,
            Map<UUID, VoiceConversation> active, Map<UUID, CallSessionService.Invitation> invitations,
            Map<UUID, CallSessionService.PlayerAccess> players, Function<UUID, String> names,
            BiFunction<Long, UUID, CallMessages.Role> roles, Function<UUID, UUID> scopes,
            BiFunction<UUID, UUID, UUID> privatePeers, boolean callsAllowed, String reason) {
        for (var call : active.values()) {
            var self = call.participants().get(viewer);
            if (self == null || !self.sessionId().equals(session)) continue;
            UUID scope = scopes.apply(call.id());
            if (scope == null) return idle(callsAllowed, "UNAVAILABLE");
            UUID peer = call.kind() == VoiceConversation.Kind.PRIVATE ? privatePeers.apply(call.id(), viewer) : null;
            if (call.kind() == VoiceConversation.Kind.PRIVATE && peer == null) return idle(callsAllowed, "UNAVAILABLE");
            var members = call.participants().values().stream().sorted(Comparator.comparing(p -> p.playerId().toString()))
                    .map(p -> new CallMessages.Participant(p.playerId(), p.sessionId(), names.apply(p.playerId()),
                            call.kind() == VoiceConversation.Kind.GROUP ? roles.apply(call.groupId(), p.playerId()) : CallMessages.Role.MEMBER,
                            !p.canSend(), !p.canReceive())).toList();
            var state = switch (call.kind()) {
                case PRIVATE -> CallMessages.State.ACTIVE;
                case GROUP -> CallMessages.State.ROOM;
                case CHANNEL -> CallMessages.State.CHANNEL;
            };
            return new CallMessages.CallSnapshot(state, call.id(), call.groupId(), members, reason, callsAllowed, scope, peer, call.channelKey(), call.voiceMode().ordinal());
        }
        for (var invitation : invitations.values()) {
            boolean caller = invitation.callerId().equals(viewer) && invitation.callerSession().equals(session);
            boolean target = invitation.targetId().equals(viewer) && invitation.targetSession().equals(session);
            if (!caller && !target) continue;
            var list = new ArrayList<CallMessages.Participant>();
            for (UUID id : List.of(invitation.callerId(), invitation.targetId())) {
                var access = players.get(id);
                if (access == null) return idle(callsAllowed, "UNAVAILABLE");
                list.add(new CallMessages.Participant(id, access.sessionId(), names.apply(id), CallMessages.Role.MEMBER,
                        access.muted() || !access.canSend(), access.deafened() || !access.canReceive()));
            }
            return new CallMessages.CallSnapshot(caller ? CallMessages.State.OUTGOING : CallMessages.State.INCOMING,
                    invitation.id(), 0, list, reason, callsAllowed, null);
        }
        return idle(callsAllowed, reason);
    }
    static CallMessages.CallSnapshot idle(boolean allowed, String reason) {
        return new CallMessages.CallSnapshot(CallMessages.State.IDLE, null, 0, List.of(), reason, allowed, null);
    }
}
