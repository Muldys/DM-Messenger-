package dmmessenger.moderation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MuteDurationParserTest {

    @Test
    void parsesDurationsAndReasonsCorrectly() {
        var timed = MuteDurationParser.parseArgs("15m флуд в чате");
        assertEquals(15 * 60_000L, timed.durationMillis());
        assertEquals("флуд в чате", timed.reason());

        var timedNoReason = MuteDurationParser.parseArgs("2h");
        assertEquals(2 * 3_600_000L, timedNoReason.durationMillis());
        assertNull(timedNoReason.reason());

        var permWithKeyword = MuteDurationParser.parseArgs("perm токсичность");
        assertNull(permWithKeyword.durationMillis());
        assertEquals("токсичность", permWithKeyword.reason());

        var reasonOnly = MuteDurationParser.parseArgs("оскорбление игроков");
        assertNull(reasonOnly.durationMillis());
        assertEquals("оскорбление игроков", reasonOnly.reason());

        var empty = MuteDurationParser.parseArgs("   ");
        assertNull(empty.durationMillis());
        assertNull(empty.reason());
    }

    @Test
    void formatsDurationsAndRemaining() {
        assertEquals("навсегда", MuteDurationParser.formatRemaining(null, 1000L));
        assertEquals("15м", MuteDurationParser.formatDuration(15 * 60_000L));
        assertEquals("2д 3ч", MuteDurationParser.formatDuration((2 * 86400L + 3 * 3600L) * 1000L));
        assertEquals("45с", MuteDurationParser.formatDuration(45_000L));
    }
}
