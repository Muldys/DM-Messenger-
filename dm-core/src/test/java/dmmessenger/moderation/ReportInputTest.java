package dmmessenger.moderation;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ReportInputTest {
    @Test void onlyExactKnownFirstArgumentCreatesPlayerReport() {
        UUID target = UUID.randomUUID();
        var parsed = ReportInput.split("  MuLdYs   мешает строить  ").resolve(target, "muldys");
        assertEquals(target, parsed.targetUuid());
        assertEquals("muldys", parsed.targetName());
        assertEquals("мешает строить", parsed.body());
        assertEquals("", ReportInput.split("muldys").resolve(target, "muldys").body());
    }

    @Test void nicknameInsideBodyAndUnknownFirstWordRemainServerReports() {
        var input = ReportInput.split("Игрок muldys строил базу и возникла ошибка сервера");
        var parsed = input.resolve(UUID.randomUUID(), "muldys");
        assertNull(parsed.targetUuid()); assertEquals(input.original(), parsed.body());
        assertNull(ReportInput.split("SomeUnknown причина").resolve(null, null).targetUuid());
        assertNull(ReportInput.split("mul причина").resolve(UUID.randomUUID(), "muldys").targetUuid());
    }

    @Test void labelsAndUuidFragmentsCannotSupplyAnAccountIdentity() {
        assertNull(ReportInput.split("5edcae6f причина").resolve(null, "5edcae6f").targetUuid());
        assertNull(ReportInput.split("<red>muldys причина").resolve(UUID.randomUUID(), "<red>muldys").targetUuid());
        assertFalse(ReportInput.split("abcdefghijklmnopq причина").mayBePlayerName());
        assertEquals("", ReportInput.split(null).original());
        assertEquals("две строки", ReportInput.split("muldys\tдве строки").remainder());
    }
}
