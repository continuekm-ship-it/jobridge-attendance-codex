package jp.jobridge.attendance.service;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AttendanceSearchCriteriaTests {
    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private final UserInputPolicy userInput = new UserInputPolicy();

    @Test
    void imp06T22AllowsSameDay() {
        var criteria = AttendanceSearchCriteria.parse("2026-01-01", "2026-01-01", null, null);
        assertEquals(START, criteria.startDate());
        assertEquals(START, criteria.endDate());
    }

    @Test
    void imp06T22Allows31DaysAndRejects32Days() {
        var criteria = AttendanceSearchCriteria.parse("2026-01-01", "2026-01-31", null, null);
        assertEquals(LocalDate.of(2026, 1, 31), criteria.endDate());
        assertInvalidPeriod("2026-01-01", "2026-02-01");
    }

    @Test
    void imp06T22AppliesTheSameLimitAcrossMonthBoundary() {
        var criteria = AttendanceSearchCriteria.parse("2026-04-15", "2026-05-15", null, null);
        assertEquals(LocalDate.of(2026, 5, 15), criteria.endDate());
        assertInvalidPeriod("2026-04-15", "2026-05-16");
    }

    @Test
    void imp06T22AppliesTheSameLimitAcrossYearBoundary() {
        var criteria = AttendanceSearchCriteria.parse("2026-12-15", "2027-01-14", null, null);
        assertEquals(LocalDate.of(2026, 12, 15), criteria.startDate());
        assertEquals(LocalDate.of(2027, 1, 14), criteria.endDate());
        assertInvalidPeriod("2026-12-15", "2027-01-15");
    }

    @Test
    void imp06T23RejectsNonexistentDatesInEitherField() {
        var invalidStart = assertThrows(IllegalArgumentException.class,
                () -> AttendanceSearchCriteria.parse("2026-02-29", "2026-03-01", null, null));
        var invalidEnd = assertThrows(IllegalArgumentException.class,
                () -> AttendanceSearchCriteria.parse("2026-04-01", "2026-04-31", null, null));
        assertEquals("INVALID_DATE", invalidStart.getMessage());
        assertEquals("INVALID_DATE", invalidEnd.getMessage());
    }

    @Test
    void imp06T23AcceptsAnExistingLeapDay() {
        var criteria = AttendanceSearchCriteria.parse("2028-02-29", "2028-02-29", null, null);
        assertEquals(LocalDate.of(2028, 2, 29), criteria.startDate());
        assertEquals(criteria.startDate(), criteria.endDate());
    }

    @Test
    void imp06T23RejectsReversedDates() {
        assertInvalidPeriod("2026-01-02", "2026-01-01");
    }

    @Test
    void imp06T26Allows100AndRejects101WithoutTruncationInEitherField() {
        for (String character : new String[]{"\u3042", "\uD842\uDFB7"}) {
            String allowed = character.repeat(100);
            String rejected = character.repeat(101);
            String padded = " \u3000" + allowed + "\u3000 ";

            assertEquals(UserInputPolicy.Result.VALID, userInput.validateSearch(padded));
            var criteria = new AttendanceSearchCriteria(START, START, padded, padded);
            assertEquals(allowed, criteria.name());
            assertEquals(allowed, criteria.kana());
            assertFiltersRejected(rejected, UserInputPolicy.Result.TOO_LONG);
        }
    }

    @Test
    void imp06T26PreservesInternalSpacesAndOriginalCharacters() {
        String name = "\uD842\uDFB7\u7530 \u3000\u82B1\u5B50";
        String kana = "\uFF94\uFF8F\uFF80\uFF9E \u3000\u30CF\u30CA\u30B3";
        var criteria = new AttendanceSearchCriteria(START, START, " \u3000" + name + " ", " " + kana + "\u3000");
        assertEquals(name, criteria.name());
        assertEquals(kana, criteria.kana());
    }

    @Test
    void imp06T26TreatsApprovedBlankValuesAsNoFilter() {
        for (String blank : new String[]{null, "", " \u3000 "}) {
            assertEquals(UserInputPolicy.Result.VALID, userInput.validateSearch(blank));
            var criteria = new AttendanceSearchCriteria(START, START, blank, blank);
            assertNull(criteria.name());
            assertNull(criteria.kana());
        }
    }

    @Test
    void imp06T26PreservesExistingInvalidCharacterAndUndecidedWhitespaceResults() {
        assertFiltersRejected(" A\n ", UserInputPolicy.Result.INVALID_FORMAT);
        assertFiltersRejected("\uD800", UserInputPolicy.Result.INVALID_FORMAT);
        assertFiltersRejected(" \u00A0 ", UserInputPolicy.Result.UNDECIDED_WHITESPACE);
    }

    private void assertFiltersRejected(String input, UserInputPolicy.Result expected) {
        assertEquals(expected, userInput.validateSearch(input));
        var invalidName = assertThrows(IllegalArgumentException.class,
                () -> new AttendanceSearchCriteria(START, START, input, null));
        var invalidKana = assertThrows(IllegalArgumentException.class,
                () -> new AttendanceSearchCriteria(START, START, null, input));
        assertEquals(expected.name(), invalidName.getMessage());
        assertEquals(expected.name(), invalidKana.getMessage());
    }

    private static void assertInvalidPeriod(String start, String end) {
        var exception = assertThrows(IllegalArgumentException.class,
                () -> AttendanceSearchCriteria.parse(start, end, null, null));
        assertEquals(UserInputPolicy.Result.INVALID_PERIOD.name(), exception.getMessage());
    }
}
