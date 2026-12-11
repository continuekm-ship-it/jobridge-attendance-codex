package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.ScheduleInputPolicy.Result.*;

class ScheduleInputPolicyTests {
    private final ScheduleInputPolicy policy = new ScheduleInputPolicy();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @Test void schT03RejectsPastDate() {
        assertEquals(PAST_DATE, policy.validateScheduleDate(TODAY.minusDays(1), TODAY));
        assertEquals(VALID, policy.validateScheduleDate(TODAY, TODAY));
        assertEquals(VALID, policy.validateScheduleDate(TODAY.plusDays(1), TODAY));
        assertEquals(REQUIRED, policy.validateScheduleDate(null, TODAY));
        assertEquals(REQUIRED, policy.validateScheduleDate(TODAY, null));
    }
    @Test void schT28RejectsBeforeEnrollment() {
        assertEquals(OUTSIDE_ENROLLMENT, policy.validateEnrollmentPeriod(TODAY.plusDays(1), null, TODAY));
        assertEquals(OUTSIDE_ENROLLMENT, policy.validateEnrollmentPeriod(null, null, TODAY));
    }
    @Test void schT29RejectsAfterEnrollment() {
        assertEquals(OUTSIDE_ENROLLMENT, policy.validateEnrollmentPeriod(TODAY.minusDays(9), TODAY, TODAY.plusDays(1)));
        assertEquals(OUTSIDE_ENROLLMENT, policy.validateEnrollmentPeriod(TODAY, TODAY.minusDays(1), TODAY));
    }
    @Test void schT30AcceptsEnrollmentBoundaries() {
        assertEquals(VALID, policy.validateEnrollmentPeriod(TODAY, null, TODAY));
        assertEquals(VALID, policy.validateEnrollmentPeriod(TODAY.minusDays(9), TODAY, TODAY));
        assertEquals(VALID, policy.validateEnrollmentPeriod(TODAY, TODAY, TODAY));
    }
    @Test void schT33AcceptsMinuteBoundaries() {
        assertEquals(LocalTime.MIDNIGHT, policy.parseTime("00:00"));
        assertEquals(LocalTime.of(23, 59), policy.parseTime("23:59"));
        assertEquals(VALID, policy.validateTimeRange(policy.parseTime("00:00"), policy.parseTime("23:59")));
        assertNull(policy.parseTime(null));
        assertNull(policy.parseTime(""));
        assertEquals(VALID, policy.validateTimeRange(null, null));
        assertEquals(VALID, policy.validateTimeRange(null, LocalTime.NOON));
        assertEquals(VALID, policy.validateTimeRange(LocalTime.NOON, null));
    }
    @Test void schT34RejectsOutOfRangeTime() {
        assertThrows(IllegalArgumentException.class, () -> policy.parseTime("24:00"));
        assertThrows(IllegalArgumentException.class, () -> policy.parseTime("-01:00"));
    }
    @Test void schT35RejectsInvalidTimeFormat() {
        for (String value : new String[]{"09:00:00", "9:00", "12:60", "09-00", " 09:00", "09:00 ", " ", "０９:００"}) {
            assertThrows(IllegalArgumentException.class, () -> policy.parseTime(value));
        }
        assertEquals(INVALID_TIME, policy.validateTimeRange(LocalTime.of(9, 0, 1), null));
        assertEquals(INVALID_TIME, policy.validateTimeRange(null, LocalTime.of(9, 0, 0, 1)));
    }
    @Test void schT36RejectsReversedTimeRange() {
        assertEquals(INVALID_RANGE, policy.validateTimeRange(LocalTime.of(15, 0), LocalTime.of(9, 0)));
        assertEquals(VALID, policy.validateTimeRange(LocalTime.of(9, 0), LocalTime.of(15, 0)));
        assertEquals(WARNING_SAME_TIME, policy.validateTimeRange(LocalTime.NOON, LocalTime.NOON));
    }
}
