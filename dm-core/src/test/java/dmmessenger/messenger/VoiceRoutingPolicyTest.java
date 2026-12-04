package dmmessenger.messenger;

import dmmessenger.chat.PlayerSnapshot;
import dmmessenger.config.ChannelDefinition;
import dmmessenger.config.ConfigSnapshot;
import dmmessenger.groups.GroupRepository.GroupDetails;
import dmmessenger.groups.GroupRepository.GroupMember;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

import static org.junit.jupiter.api.Assertions.*;

class VoiceRoutingPolicyTest {
    private static final ConfigSnapshot CONFIG = new ConfigSnapshot(null, Map.of(
            "admin", channel("admin"), "local", channel("local"), "global", channel("global")),
            List.of(), Map.of(), Map.of(), Map.of());

    @Test void refreshCannotSwitchTheTargetOrAddNewAndReconnectedListeners() {
        PlayerSnapshot sender = player();
        PlayerSnapshot retained = player();
        PlayerSnapshot oldSession = player();
        PlayerSnapshot movedAway = player();
        PlayerSnapshot reconnected = new PlayerSnapshot(oldSession.uuid(), oldSession.name(), "world", 0, 0, 2);
        PlayerSnapshot distant = new PlayerSnapshot(movedAway.uuid(), movedAway.name(), "world", 500, 500, 1);
        var original = VoiceRoutingPolicy.channel(CONFIG, "general", false, sender,
                List.of(sender, retained, oldSession, movedAway), uuid -> true, (uuid, permission) -> true);
        var players = List.of(sender, retained, reconnected, distant, player());

        var differentRoute = VoiceRoutingPolicy.channel(CONFIG, "general", true, sender, players,
                uuid -> true, (uuid, permission) -> true);
        assertTrue(VoiceRoutingPolicy.retainedRecipients(original, differentRoute).isEmpty());
        assertEquals("general:local", VoiceRoutingPolicy.target(original));
        var current = VoiceRoutingPolicy.channel(CONFIG, VoiceRoutingPolicy.target(original), true, sender, players,
                uuid -> true, (uuid, permission) -> true);
        assertEquals(List.of(sender, retained), VoiceRoutingPolicy.retainedRecipients(original, current));
    }

    @Test void staffSendPermissionDoesNotGrantReadAccess() {
        PlayerSnapshot sender = player();
        PlayerSnapshot staff = player();
        PlayerSnapshot unrelated = player();
        Set<UUID> readers = new java.util.HashSet<>(Set.of(staff.uuid()));
        BiPredicate<UUID, String> allowed = (uuid, permission) -> !permission.equals("admin.read") || readers.contains(uuid);
        var players = List.of(sender, staff, unrelated);
        var original = VoiceRoutingPolicy.channel(CONFIG, "admin", false, sender, players, uuid -> true, allowed);
        assertNull(original.denial());
        assertEquals(List.of(staff), original.recipients());
        assertFalse(VoiceRoutingPolicy.canRead(CONFIG, "admin", sender.uuid(), allowed));
        assertTrue(VoiceRoutingPolicy.canRead(CONFIG, "admin", staff.uuid(), allowed));

        readers.remove(staff.uuid());
        readers.add(unrelated.uuid());
        var refreshed = VoiceRoutingPolicy.channel(CONFIG, "admin", false, sender, players, uuid -> true, allowed);
        assertTrue(VoiceRoutingPolicy.retainedRecipients(original, refreshed).isEmpty());
        assertFalse(VoiceRoutingPolicy.canRead(CONFIG, "admin", staff.uuid(), allowed));
    }

    @Test void groupRefreshUsesCurrentMembershipByUuid() {
        PlayerSnapshot sender = player();
        PlayerSnapshot member = player();
        PlayerSnapshot other = player();
        List<PlayerSnapshot> players = List.of(sender, member, other);
        var original = VoiceRoutingPolicy.group(CONFIG, group(sender, sender, member), sender, players, uuid -> true);
        var refreshed = VoiceRoutingPolicy.group(CONFIG, group(sender, sender, other), sender, players, uuid -> true);
        assertEquals(List.of(sender, member), original.recipients());
        assertEquals(List.of(sender), VoiceRoutingPolicy.retainedRecipients(original, refreshed));
        var removedSender = VoiceRoutingPolicy.group(CONFIG, group(sender, member, other), sender, players, uuid -> true);
        assertEquals(VoiceRoutingPolicy.Denial.NOT_ALLOWED, removedSender.denial());
        assertTrue(VoiceRoutingPolicy.retainedRecipients(original, removedSender).isEmpty());
    }

    private static GroupDetails group(PlayerSnapshot owner, PlayerSnapshot... members) {
        return new GroupDetails(1, "Group", owner.uuid(), owner.name(), false, true, 0,
                List.of(members).stream().map(player -> new GroupMember(player.uuid(), player.name(), 0, false)).toList());
    }

    private static PlayerSnapshot player() {
        return new PlayerSnapshot(UUID.randomUUID(), "SameName", "world", 0, 0, 1);
    }

    private static ChannelDefinition channel(String id) {
        return new ChannelDefinition(id, true, id, id + ".read", id + ".send", "tab", "{message}", 64, "!", true);
    }
}
