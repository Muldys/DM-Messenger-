package dmmessenger.format;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NoticeTextTest {
    @Test
    void legacyStyleStillAppliesToBody() {
        StyledText notice = NoticeText.parse("§c§l[DM] Error [DM] §bDetails");
        assertEquals("[DM] Error [DM] Details", notice.plainText());
        assertEquals(0xFFAA00, notice.children().get(0).style().color().rgb());
        assertEquals(0xFF5555, notice.children().get(1).style().color().rgb());
        assertEquals(0x55FFFF, notice.children().get(notice.children().size() - 1).style().color().rgb());
        assertEquals(notice.children().get(0).style().decorations(), notice.children().get(1).style().decorations());
    }

    @Test
    void reportNotificationUpdatesOnlyTheOldLeadingPrefix() {
        String old = "§c[SoT] Report text contains [SoT] and [DM]";
        StyledText report = NoticeText.parseReportNotification(old);
        assertEquals("[DM] Report text contains [SoT] and [DM]", report.plainText());
        assertEquals(0xFFAA00, report.children().get(0).style().color().rgb());
        assertEquals(0xFF5555, report.children().get(report.children().size() - 1).style().color().rgb());
        assertEquals("[SoT] Report text contains [SoT] and [DM]", NoticeText.parse(old).plainText());
    }
}
