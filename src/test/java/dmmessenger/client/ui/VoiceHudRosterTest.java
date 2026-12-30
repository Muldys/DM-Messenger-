package dmmessenger.client.ui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

import dmmessenger.client.ui.VoiceHudRoster.Member;

class VoiceHudRosterTest {
    private final Object connection = new Object();
    private final UUID scope = new UUID(1, 1);
    private final List<VoiceHudRoster.Member> members = IntStream.rangeClosed(1, 6)
            .mapToObj(i -> new VoiceHudRoster.Member(new UUID(0, i), "Player" + i, false, false)).toList();

    @Test void sixthJoinedMemberIsPromotedWhenTheyStartSpeaking() {
        var roster = new VoiceHudRoster();
        var quiet = roster.update(connection, scope, members, Set.of(), 0);
        assertEquals(5, quiet.size());
        UUID sixth = members.get(5).id();
        assertFalse(ids(quiet).contains(sixth));
        var speaking = roster.update(connection, scope, members, Set.of(sixth), 1);
        assertEquals(sixth, speaking.get(0).member().id());
        assertTrue(speaking.get(0).speaking());
        assertEquals(5, speaking.size());
    }

    @Test void newestUtteranceWinsWithoutContinuousTalkOrPacketGapsReorderingEachFrame() {
        var roster = new VoiceHudRoster();
        UUID first = members.get(0).id(), sixth = members.get(members.size() - 1).id();
        roster.update(connection, scope, members, Set.of(first), 0);
        var promoted = roster.update(connection, scope, members, Set.of(first, sixth), 1);
        assertEquals(sixth, promoted.get(0).member().id());
        assertEquals(ids(promoted), ids(roster.update(connection, scope, members, Set.of(first, sixth), 2)));
        var gap = roster.update(connection, scope, members, Set.of(first), 3);
        assertTrue(gap.get(0).speaking());
        assertEquals(ids(promoted), ids(gap));
        assertEquals(ids(promoted), ids(roster.update(connection, scope, members, Set.of(first, sixth), 4)));
        var afterHangover = roster.update(connection, scope, members, Set.of(first), VoiceHudRoster.HANGOVER + 5);
        assertEquals(first, afterHangover.get(0).member().id());
        var newUtterance = roster.update(connection, scope, members, Set.of(first, sixth), VoiceHudRoster.HANGOVER + 6);
        assertEquals(sixth, newUtterance.get(0).member().id());
    }

    @Test void proximityShowsOnlyRecentAudibleSpeakersThenExpiresThem() {
        var roster = new VoiceHudRoster();
        assertTrue(roster.update(connection, null, members, Set.of(), 0).isEmpty());
        UUID sixth = members.get(members.size() - 1).id();
        var entries = roster.update(connection, null, members, Set.of(sixth), 1);
        assertEquals(List.of(sixth), ids(entries));
        var quiet = roster.update(connection, null, List.of(), Set.of(), VoiceHudRoster.HANGOVER + 2);
        assertEquals(List.of(sixth), ids(quiet));
        assertFalse(quiet.get(0).speaking());
        assertTrue(roster.update(connection, null, List.of(), Set.of(), VoiceHudRoster.RECENT + 1).isEmpty());
    }

    @Test void leavingChannelOrChangingConnectionCannotRetainOldMembersOrPromotions() {
        var roster = new VoiceHudRoster();
        UUID sixth = members.get(members.size() - 1).id();
        roster.update(connection, scope, members, Set.of(sixth), 0);
        assertTrue(roster.update(connection, null, List.of(), Set.of(), 1).isEmpty());
        roster.update(connection, null, members, Set.of(sixth), 2);
        assertTrue(roster.update(new Object(), null, List.of(), Set.of(), 3).isEmpty());
        roster.update(connection, scope, members, Set.of(sixth), 4);
        assertEquals(members.get(0).id(), roster.update(connection, new UUID(2, 2), members, Set.of(), 5)
                .get(0).member().id());
        roster.clear();
        assertEquals(0, roster.trackedCount());
        assertTrue(roster.update(null, null, members, Set.of(sixth), 6).isEmpty());
    }

    @Test void serverMembershipAndMuteUpdatesImmediatelyRemoveStaleTalkers() {
        var roster = new VoiceHudRoster();
        var sixth = members.get(members.size() - 1);
        roster.update(connection, scope, members, Set.of(sixth.id()), 0);
        var changed = new ArrayList<>(members);
        changed.set(5, new VoiceHudRoster.Member(sixth.id(), sixth.name(), true, false));
        assertTrue(roster.update(connection, scope, changed, Set.of(sixth.id()), 1).stream()
                .noneMatch(VoiceHudRoster.Entry::speaking));
        changed.remove(changed.size() - 1);
        assertFalse(ids(roster.update(connection, scope, changed, Set.of(sixth.id()), 2)).contains(sixth.id()));
    }

    @Test void proximityTrackingRemainsBoundedUnderManyDistinctTalkers() {
        var roster = new VoiceHudRoster();
        for (int i = 1; i <= 500; i++) {
            UUID id = new UUID(3, i);
            var entries = roster.update(connection, null,
                    List.of(new VoiceHudRoster.Member(id, "Speaker", false, false)), Set.of(id),
                    i * 1_000_000L);
            assertTrue(entries.size() <= VoiceHudRoster.MAX_VISIBLE);
            assertTrue(roster.trackedCount() <= VoiceHudRoster.MAX_TRACKED);
            assertEquals(id, entries.get(0).member().id());
        }
        assertEquals(VoiceHudRoster.MAX_TRACKED, roster.trackedCount());
    }

    private static List<UUID> ids(List<VoiceHudRoster.Entry> entries) {
        return entries.stream().map(entry -> entry.member().id()).collect(Collectors.toList());
    }
}
