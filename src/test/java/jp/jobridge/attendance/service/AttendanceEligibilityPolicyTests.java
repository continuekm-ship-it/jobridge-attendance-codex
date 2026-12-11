package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.service.AttendanceEligibilityPolicy.Evaluation;
import jp.jobridge.attendance.service.AttendanceEligibilityPolicy.Operation;
import static jp.jobridge.attendance.service.AttendanceEligibilityPolicy.Operation.*;
import static jp.jobridge.attendance.service.AttendanceEligibilityPolicy.Decision.*;
import static jp.jobridge.attendance.service.AttendanceEligibilityPolicy.Reason.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceEligibilityPolicyTests {
    private final AttendanceEligibilityPolicy policy = new AttendanceEligibilityPolicy();
    private static final LocalDate TODAY = day(10);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static LocalDate day(int day) { return LocalDate.of(2026, 12, day); }
    private static UserStatusHistory history(long id, long userId, int effective, int hour,
                                              UserStatus status, LocalDate start, LocalDate end) {
        LocalDate date = day(effective);
        return new UserStatusHistory(id, userId, date, status, start, end, 1L,
                date.atTime(hour, 0).atZone(JST).toInstant().toEpochMilli());
    }
    private static final UserStatusHistory H201 = history(201, 101, 1, 9, UserStatus.ACTIVE, day(1), null);
    private static final UserStatusHistory H202 = history(202, 101, 8, 10, UserStatus.SUSPENDED, day(1), null);
    private static final UserStatusHistory H203 = history(203, 101, 8, 14, UserStatus.ACTIVE, day(1), null);
    private static final UserStatusHistory H204 = history(204, 101, 8, 14, UserStatus.SUSPENDED, day(1), null);
    private static final UserStatusHistory H205 = history(205, 101, 10, 10, UserStatus.ACTIVE, day(1), null);
    private Evaluation evaluate(long user, LocalDate date, Operation operation, List<UserStatusHistory> rows) {
        return policy.evaluateManual(user, true, date, TODAY, operation, rows);
    }

    @Test void atdT19NormalHistoricalEnrollment() {
        for (Operation operation : Operation.values()) {
            var result = evaluate(101, day(5), operation, List.of(H205, H203, H201));
            assertEquals(NORMAL, result.decision());
            assertEquals(Set.of(), result.reasons());
            assertEquals(H201, result.history().orElseThrow());
            assertEquals(101L, result.userId());
            assertEquals(day(5), result.targetDate());
            assertEquals(operation, result.operation());
            assertEquals(NORMAL, evaluate(101, day(1), operation, List.of(H201)).decision());
            var u103 = history(301, 103, 1, 9, UserStatus.ACTIVE, day(1), day(10));
            assertEquals(NORMAL, evaluate(103, TODAY, operation, List.of(u103)).decision());
            var u108 = history(308, 108, 10, 9, UserStatus.ACTIVE, TODAY, TODAY);
            assertEquals(NORMAL, evaluate(108, TODAY, operation, List.of(u108)).decision());
        }
    }

    @Test void atdT20UnknownHistoryWithoutFallback() {
        var h209 = history(209, 109, 10, 10, UserStatus.ACTIVE, day(1), null);
        for (Operation operation : Operation.values()) {
            for (List<UserStatusHistory> rows : List.of(List.of(h209, H201), List.of(H201), List.<UserStatusHistory>of())) {
                var result = evaluate(109, day(8), operation, rows);
                assertEquals(CONFIRMATION_REQUIRED, result.decision());
                assertEquals(Set.of(HISTORY_UNKNOWN), result.reasons());
                assertTrue(result.history().isEmpty());
            }
            assertEquals(NORMAL, evaluate(109, TODAY, operation, List.of(h209)).decision());
        }
    }

    @Test void atdT21ExceptionReasonsAndInvalidInput() {
        var u102 = history(302, 102, 1, 9, UserStatus.ACTIVE, day(10), null);
        var endedPeriod = history(303, 103, 1, 9, UserStatus.ACTIVE, day(1), day(9));
        var u104 = history(304, 104, 1, 9, UserStatus.SUSPENDED, day(1), null);
        var u105 = history(305, 105, 1, 9, UserStatus.GRADUATED, LocalDate.of(2026, 11, 1), day(9));
        var u106 = history(306, 106, 1, 9, UserStatus.ENDED, LocalDate.of(2026, 11, 1), day(9));
        for (Operation operation : Operation.values()) {
            for (UserStatusHistory row : List.of(u102, endedPeriod, u104, u105, u106)) {
                LocalDate date = row.userId() == 102 ? day(9) : TODAY;
                Set<AttendanceEligibilityPolicy.Reason> expected = switch ((int) row.userId()) {
                    case 102, 103 -> Set.of(OUTSIDE_ENROLLMENT);
                    case 104 -> Set.of(NON_ACTIVE);
                    case 105, 106 -> Set.of(OUTSIDE_ENROLLMENT, NON_ACTIVE);
                    default -> throw new AssertionError();
                };
                var result = evaluate(row.userId(), date, operation, List.of(row));
                assertEquals(CONFIRMATION_REQUIRED, result.decision());
                assertEquals(expected, result.reasons());
                assertEquals(row, result.history().orElseThrow());
                assertThrows(UnsupportedOperationException.class, () -> result.reasons().add(HISTORY_UNKNOWN));
            }
            for (UserStatusHistory row : List.of(u105, u106)) {
                assertEquals(Set.of(NON_ACTIVE), evaluate(row.userId(), day(9), operation, List.of(row)).reasons());
            }
            var future = evaluate(101, TODAY.plusDays(1), operation, List.of(H201));
            assertEquals(REJECTED, future.decision());
            assertEquals(Set.of(FUTURE_DATE), future.reasons());
            assertTrue(future.history().isEmpty());
            var missing = policy.evaluateManual(999, false, TODAY, TODAY, operation, List.of());
            assertEquals(REJECTED, missing.decision());
            assertEquals(Set.of(USER_NOT_FOUND), missing.reasons());
            assertTrue(missing.history().isEmpty());
        }
        assertThrows(IllegalArgumentException.class, () -> evaluate(101, TODAY, MANUAL_CREATE, List.of(H201, H201)));
        assertThrows(IllegalArgumentException.class, () -> evaluate(101, TODAY, MANUAL_CREATE, Arrays.asList(H201, null)));
        assertThrows(IllegalArgumentException.class, () -> evaluate(0, TODAY, MANUAL_CREATE, List.of()));
        assertThrows(IllegalArgumentException.class, () -> evaluate(101, null, MANUAL_CREATE, List.of()));
        assertThrows(IllegalArgumentException.class, () -> evaluate(101, TODAY, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> evaluate(101, TODAY, MANUAL_CREATE, null));
        assertThrows(IllegalArgumentException.class, () -> policy.evaluateManual(101, true, TODAY, null, MANUAL_CREATE, List.of()));
    }

    @Test void atdT22PastCorrectionAndChangedEvidence() {
        var ended = history(206, 101, 10, 15, UserStatus.ENDED, day(1), day(9));
        var past = evaluate(101, day(5), MANUAL_CORRECT, List.of(ended, H201));
        assertEquals(NORMAL, past.decision());
        assertEquals(H201, past.history().orElseThrow());
        assertEquals(past, evaluate(101, day(5), MANUAL_CORRECT, List.of(H201)));
        assertEquals(CONFIRMATION_REQUIRED, evaluate(101, TODAY, MANUAL_CORRECT, List.of(H201, ended)).decision());
        var before = evaluate(101, day(8), MANUAL_CORRECT, List.of(H202, H201, H203));
        assertEquals(NORMAL, before.decision());
        assertEquals(H203, before.history().orElseThrow());
        var after = evaluate(101, day(8), MANUAL_CORRECT, List.of(H204, H203, H201, H202, H205));
        assertEquals(CONFIRMATION_REQUIRED, after.decision());
        assertEquals(Set.of(NON_ACTIVE), after.reasons());
        assertEquals(H204, after.history().orElseThrow());
        assertNotEquals(before, after);
        // A new applicable history with the same decision still changes evidence.
        var sameDecision = history(207, 101, 8, 15, UserStatus.ACTIVE, day(1), null);
        var changed = evaluate(101, day(8), MANUAL_CORRECT, List.of(H203, sameDecision, H201));
        assertEquals(NORMAL, changed.decision());
        assertEquals(sameDecision, changed.history().orElseThrow());
        assertNotEquals(before, changed);
    }
}
