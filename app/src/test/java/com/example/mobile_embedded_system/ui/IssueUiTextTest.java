package com.example.mobile_embedded_system.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Экран выпуска кода: разбор userId, вид секрета, срок действия, строка итога состава. */
public class IssueUiTextTest {

    @Test
    public void userIdIsAPositiveDecimalNumber() {
        assertEquals(Long.valueOf(1002L), IssueUiText.parseUserId(" 1002 "));
        assertNull(IssueUiText.parseUserId(""));
        assertNull(IssueUiText.parseUserId(null));
        assertNull(IssueUiText.parseUserId("0"));
        assertNull(IssueUiText.parseUserId("-5"));
        assertNull(IssueUiText.parseUserId("10 02"));
        assertNull(IssueUiText.parseUserId("0x10"));
        assertNull(IssueUiText.parseUserId("1234567890123456789012"));
    }

    @Test
    public void secretIsShownInGroupsOfFour() {
        assertEquals("ABCD-EFGH-2345", IssueUiText.groupSecret("ABCDEFGH2345"));
        assertEquals("ABCD-EFGH-2345", IssueUiText.groupSecret("abcd efgh-2345"));
        assertEquals("ABCD-EFGH-2345", IssueUiText.groupSecret("ABCD-EFGH-2345"));
        // не секрет: показывается как есть, а не теряется
        assertEquals("abc", IssueUiText.groupSecret("abc"));
        assertEquals("", IssueUiText.groupSecret(null));
    }

    @Test
    public void minutesLeftRoundUpAndStopAtZero() {
        long now = 1_000_000L;
        assertEquals(30L, IssueUiText.minutesLeft(now + 30 * 60_000L, now));
        assertEquals(30L, IssueUiText.minutesLeft(now + 29 * 60_000L + 1L, now));
        assertEquals(1L, IssueUiText.minutesLeft(now + 1L, now));
        assertEquals(0L, IssueUiText.minutesLeft(now, now));
        assertEquals(0L, IssueUiText.minutesLeft(now - 5L, now));
    }

    @Test
    public void expiryLabelNamesMinutesOrExpiry() {
        long now = 5_000L;
        assertEquals("Действует ещё 12 мин.", IssueUiText.expiryLabel(now + 12 * 60_000L, now));
        assertTrue(IssueUiText.expiryLabel(now - 1L, now).contains("истёк"));
    }

    @Test
    public void rosterSummaryNamesRefusalsOnlyWhenThereAreAny() {
        assertEquals("состав применён: 3", IssueUiText.rosterSummary(3, 0, 0));
        assertEquals("состав применён: 2, уже были: 1, не внесены: 4", IssueUiText.rosterSummary(2, 1, 4));
    }

    @Test
    public void missingOutcomeIsNotSilentSuccess() {
        assertTrue(IssueUiText.registerOutcomeText(null, 1002L, 77L).contains("не внесён"));
    }
}
