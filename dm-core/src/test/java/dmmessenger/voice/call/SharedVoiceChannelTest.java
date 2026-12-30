package dmmessenger.voice.call;

import org.junit.jupiter.api.Test;
import java.util.*;
import static dmmessenger.voice.call.CallSessionService.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class SharedVoiceChannelTest {
    private final Map<UUID, CallSessionService.PlayerAccess> players = new LinkedHashMap<>();
    private final Map<String, Map<UUID, CallSessionService.ChannelPermissions>> permissions = new HashMap<>();
    private final CallSessionService calls = new CallSessionService(() -> 0L, (first, second) -> true);

    @Test void twoFixedChannelsRequireOwnJoinsAndShareTheSingleActiveModeWithPrivateAndGroups() {
        var first = player(); var second = player(); var admin = player();
        allow("general", first, true, true); allow("general", second, true, true); allow("admin", admin, true, true);
        allow("admin", first, true, true); publish();
        UUID general = calls.joinChannel(first.playerId(), first.sessionId(), "general").conversationId();
        assertEquals(Set.of(first.playerId()), calls.snapshot().get(general).participants().keySet());
        assertEquals(general, calls.joinChannel(first.playerId(), first.sessionId(), "general").conversationId());
        assertEquals(BUSY, calls.joinChannel(first.playerId(), first.sessionId(), "admin").code());
        assertEquals(BUSY, calls.joinPrivate(first.playerId(), first.sessionId(), second.playerId()).code());
        UUID moderation = calls.joinChannel(admin.playerId(), admin.sessionId(), "admin").conversationId();
        assertNotEquals(general, moderation);
        assertEquals(general, calls.joinChannel(second.playerId(), second.sessionId(), "general").conversationId());
        var channel = calls.snapshot().get(general);
        assertEquals(VoiceConversation.Kind.CHANNEL, channel.kind()); assertEquals("general", channel.channelKey());
        assertEquals(Set.of(first.playerId(), second.playerId()), channel.participants().keySet());
        assertEquals(Set.of(admin.playerId()), calls.snapshot().get(moderation).participants().keySet());
        assertEquals(FORBIDDEN, calls.end(first.playerId(), first.sessionId(), general).code());
        assertEquals(OK, calls.leave(first.playerId(), first.sessionId()).code());
        calls.publish(players.values(), List.of(new CallSessionService.GroupAccess(1, true,
                Map.of(first.playerId(), CallSessionService.Role.MEMBER))), channelFacts());
        assertEquals(OK, calls.joinGroup(first.playerId(), first.sessionId(), 1).code());
        assertEquals(BUSY, calls.joinChannel(first.playerId(), first.sessionId(), "general").code());
    }

    @Test void unknownUnauthorizedUnreadyOrStaleJoinsCannotCreateOrDiscoverAnAudience() {
        var first = player(); var second = player(); allow("general", first, true, true); publish();
        for (String key : new String[]{"admin", "custom", "Admin", "general:1", "", null})
            assertEquals(FORBIDDEN, calls.joinChannel(second.playerId(), second.sessionId(), key).code());
        assertTrue(calls.snapshot().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new CallSessionService.ChannelAccess("custom", Map.of()));
        assertEquals(STALE_SESSION, calls.joinChannel(first.playerId(), UUID.randomUUID(), "general").code());
        players.put(first.playerId(), new CallSessionService.PlayerAccess(first.playerId(), first.sessionId(), false, true, true, true, false, false)); publish();
        assertEquals(UNAVAILABLE, calls.joinChannel(first.playerId(), first.sessionId(), "general").code());
        assertTrue(calls.snapshot().isEmpty());
    }

    @Test void directionalRightsChangeEffectiveAudienceAndCompleteRevocationRemovesMembership() {
        var reader = player(); var sender = player();
        allow("admin", reader, false, true); allow("admin", sender, true, false); publish();
        UUID id = calls.joinChannel(reader.playerId(), reader.sessionId(), "admin").conversationId();
        calls.joinChannel(sender.playerId(), sender.sessionId(), "admin");
        var members = calls.snapshot().get(id).participants();
        assertFalse(members.get(reader.playerId()).canSend()); assertTrue(members.get(reader.playerId()).canReceive());
        assertTrue(members.get(sender.playerId()).canSend()); assertFalse(members.get(sender.playerId()).canReceive());
        allow("admin", reader, false, false); publish();
        assertEquals(Set.of(sender.playerId()), calls.snapshot().get(id).participants().keySet());
        assertEquals(FORBIDDEN, calls.joinChannel(reader.playerId(), reader.sessionId(), "admin").code());
        players.put(sender.playerId(), new CallSessionService.PlayerAccess(sender.playerId(), sender.sessionId(), true, true, true, true, true, false)); publish();
        assertFalse(calls.snapshot().get(id).participants().get(sender.playerId()).canSend(), "Server mute intersects channel send rights");
        permissions.clear(); publish();
        assertTrue(calls.snapshot().isEmpty(), "Disabled or missing channel access closes the last membership");
    }

    @Test void roomAndGlobalLimitsApplyAndEmptySharedChannelGetsFreshIdentity() {
        var first = player(); var second = player();
        for (var player : List.of(first, second)) { allow("general", player, true, true); allow("admin", player, true, true); }
        var small = new CallSessionService(() -> 0L, (a, b) -> true, new CallSessionService.Limits(1, 1, 4, 100, 10));
        small.publish(players.values(), List.of(), channelFacts());
        UUID id = small.joinChannel(first.playerId(), first.sessionId(), "general").conversationId();
        assertEquals(FULL, small.joinChannel(second.playerId(), second.sessionId(), "general").code());
        assertEquals(FULL, small.joinChannel(second.playerId(), second.sessionId(), "admin").code());
        assertEquals(id, small.joinChannel(first.playerId(), first.sessionId(), "general").conversationId());
        small.leave(first.playerId(), first.sessionId());
        UUID fresh = small.joinChannel(second.playerId(), second.sessionId(), "general").conversationId();
        assertNotEquals(id, fresh);
    }

    @Test void defaultSharedChannelCapacityIsExactlySixtyFourActualParticipants() {
        var all = new ArrayList<CallSessionService.PlayerAccess>();
        for (int i = 0; i < 65; i++) { var player = player(); all.add(player); allow("general", player, true, true); }
        publish(); UUID id = null;
        for (int i = 0; i < 64; i++) {
            var player = all.get(i); var result = calls.joinChannel(player.playerId(), player.sessionId(), "general");
            assertEquals(OK, result.code()); if (id == null) id = result.conversationId(); else assertEquals(id, result.conversationId());
        }
        var extra = all.get(all.size() - 1);
        assertEquals(FULL, calls.joinChannel(extra.playerId(), extra.sessionId(), "general").code());
        assertEquals(64, calls.snapshot().get(id).participants().size());
    }

    @Test void reconnectDoesNotAutoRejoinAndStaleDisconnectCannotRevokeNewMembership() {
        var first = player(); var second = player();
        allow("general", first, true, true); allow("general", second, true, true); publish();
        UUID id = calls.joinChannel(first.playerId(), first.sessionId(), "general").conversationId();
        calls.joinChannel(second.playerId(), second.sessionId(), "general");
        var fresh = new CallSessionService.PlayerAccess(second.playerId(), UUID.randomUUID(), true, true, true, true, false, false);
        players.put(fresh.playerId(), fresh); publish();
        assertEquals(Set.of(first.playerId()), calls.snapshot().get(id).participants().keySet());
        assertEquals(STALE_SESSION, calls.joinChannel(second.playerId(), second.sessionId(), "general").code());
        assertEquals(id, calls.joinChannel(fresh.playerId(), fresh.sessionId(), "general").conversationId());
        calls.disconnect(second.playerId(), second.sessionId());
        assertEquals(2, calls.snapshot().get(id).participants().size());
    }

    private CallSessionService.PlayerAccess player() {
        var player = new CallSessionService.PlayerAccess(UUID.randomUUID(), UUID.randomUUID(), true, true, true, true, false, false);
        players.put(player.playerId(), player); return player;
    }
    private void allow(String key, CallSessionService.PlayerAccess player, boolean send, boolean receive) {
        permissions.computeIfAbsent(key, ignored -> new HashMap<>()).put(player.playerId(), new CallSessionService.ChannelPermissions(send, receive));
    }
    private List<CallSessionService.ChannelAccess> channelFacts() {
        return permissions.entrySet().stream().map(entry -> new CallSessionService.ChannelAccess(entry.getKey(), entry.getValue())).toList();
    }
    private void publish() { calls.publish(players.values(), List.of(), channelFacts()); }
}
