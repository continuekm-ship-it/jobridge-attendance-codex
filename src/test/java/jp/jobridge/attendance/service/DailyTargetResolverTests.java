package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import static jp.jobridge.attendance.service.DailyTargetResolver.*;
import static org.junit.jupiter.api.Assertions.*;

class DailyTargetResolverTests {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final LocalDate DEC1 = TODAY.withDayOfMonth(1);
    private static final LocalDate DEC8 = TODAY.withDayOfMonth(8);
    private static final LocalDate DEC9 = TODAY.withDayOfMonth(9);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final DailyTargetResolver resolver = new DailyTargetResolver();

    private static CurrentUser user(long id, UserStatus status, LocalDate start, LocalDate end) {
        return new CurrentUser(id, status, start, end);
    }
    private static UserStatusHistory history(long id, long userId, LocalDate effective, int hour,
                                             UserStatus status, LocalDate start, LocalDate end) {
        return new UserStatusHistory(id, userId, effective, status, start, end, 1L,
                effective.atTime(hour, 0).atZone(JST).toInstant().toEpochMilli());
    }
    private static AttendanceRef row(long id, long userId, LocalDate date, boolean deleted) {
        return new AttendanceRef(id, userId, date, deleted);
    }
    private Evaluation today(CurrentUser user, AttendanceRef... rows) {
        return resolver.resolve(user, TODAY, TODAY, List.of(), List.of(rows));
    }
    private static void expect(Evaluation actual, Decision decision, Basis basis, Set<Reason> reasons,
                               AttendanceRef active, UserStatusHistory history) {
        assertEquals(decision, actual.decision());
        assertEquals(basis, actual.basis());
        assertEquals(reasons, actual.reasons());
        assertEquals(java.util.Optional.ofNullable(active), actual.activeAttendance());
        assertEquals(java.util.Optional.ofNullable(history), actual.history());
        assertEquals(active != null && !reasons.isEmpty(), actual.inconsistent());
    }
    @Test void imp06T08InclusivePeriod() {
        for (CurrentUser u : List.of(user(102, UserStatus.ACTIVE, TODAY, null),
                user(103, UserStatus.ACTIVE, DEC1, TODAY), user(108, UserStatus.ACTIVE, TODAY, TODAY))) {
            Evaluation e = today(u);
            expect(e, Decision.TARGET, Basis.CURRENT, Set.of(), null, null);
            assertEquals(u.userId(), e.userId());
            assertEquals(TODAY, e.targetDate());
        }
        var h = history(301, 108, DEC8, 9, UserStatus.ACTIVE, DEC8, DEC8);
        expect(resolver.resolve(user(108, UserStatus.ACTIVE, TODAY, TODAY), DEC8, TODAY, List.of(h), List.of()),
                Decision.TARGET, Basis.HISTORY, Set.of(), null, h);
        var u = user(101, UserStatus.ACTIVE, DEC1, null);
        expect(resolver.resolve(u, TODAY.plusDays(1), TODAY, List.of(), List.of()),
                Decision.FUTURE_DATE, Basis.NOT_EVALUATED, Set.of(), null, null);
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, TODAY.plusDays(1), TODAY,
                List.of(), List.of(row(1, 101, TODAY.plusDays(1), false))));
    }
    @Test void imp06T09NonActiveWithoutAttendance() {
        expect(today(user(104, UserStatus.SUSPENDED, DEC1, null)), Decision.OUTSIDE_TARGET,
                Basis.CURRENT, Set.of(Reason.NON_ACTIVE), null, null);
        for (CurrentUser u : List.of(user(105, UserStatus.GRADUATED, DEC1.minusMonths(1), DEC9),
                user(106, UserStatus.ENDED, DEC1.minusMonths(1), DEC9))) {
            expect(today(u), Decision.OUTSIDE_TARGET, Basis.CURRENT,
                    Set.of(Reason.NON_ACTIVE, Reason.OUTSIDE_ENROLLMENT), null, null);
            AttendanceRef a = row(10, u.userId(), TODAY, false);
            expect(today(u, a), Decision.TARGET, Basis.CURRENT,
                    Set.of(Reason.NON_ACTIVE, Reason.OUTSIDE_ENROLLMENT), a, null);
        }
    }
    @Test void imp06T10OutsideWithAttendance() {
        var u = user(107, UserStatus.ACTIVE, TODAY.plusDays(1), null);
        var a = row(11, 107, TODAY, false);
        expect(today(u), Decision.OUTSIDE_TARGET, Basis.CURRENT, Set.of(Reason.OUTSIDE_ENROLLMENT), null, null);
        expect(today(u, a), Decision.TARGET, Basis.CURRENT, Set.of(Reason.OUTSIDE_ENROLLMENT), a, null);
        var ended = user(103, UserStatus.ACTIVE, DEC1, DEC9);
        expect(today(ended, row(12, 103, TODAY, false)), Decision.TARGET, Basis.CURRENT,
                Set.of(Reason.OUTSIDE_ENROLLMENT), row(12, 103, TODAY, false), null);
    }
    @Test void imp06T11UnknownWithAttendance() {
        var u = user(109, UserStatus.ACTIVE, DEC1, null);
        var h = history(209, 109, TODAY, 10, UserStatus.ACTIVE, DEC1, null);
        var a = row(13, 109, DEC8, false);
        expect(resolver.resolve(u, DEC8, TODAY, List.of(h), List.of(a)), Decision.TARGET,
                Basis.HISTORY_UNKNOWN, Set.of(Reason.HISTORY_UNKNOWN), a, null);
    }
    @Test void imp06T12UnknownWithoutAttendance() {
        var u = user(109, UserStatus.ACTIVE, DEC1, null);
        var h = history(209, 109, TODAY, 10, UserStatus.ACTIVE, DEC1, null);
        var other = history(201, 101, DEC1, 9, UserStatus.ACTIVE, DEC1, null);
        expect(resolver.resolve(u, DEC8, TODAY, List.of(h, other), List.of()), Decision.REVIEW_REQUIRED,
                Basis.HISTORY_UNKNOWN, Set.of(Reason.HISTORY_UNKNOWN), null, null);
        expect(resolver.resolve(u, DEC8, TODAY, List.of(), List.of()), Decision.REVIEW_REQUIRED,
                Basis.HISTORY_UNKNOWN, Set.of(Reason.HISTORY_UNKNOWN), null, null);
        // Today uses current facts even when no history exists.
        expect(today(u), Decision.TARGET, Basis.CURRENT, Set.of(), null, null);
    }
    @Test void imp06T13HistoryOrdering() {
        var u = user(101, UserStatus.ACTIVE, DEC1, null);
        var h201 = history(201, 101, DEC1, 9, UserStatus.ACTIVE, DEC1, null);
        var h202 = history(202, 101, DEC8, 10, UserStatus.SUSPENDED, DEC1, null);
        var h203 = history(203, 101, DEC8, 14, UserStatus.ACTIVE, DEC1, null);
        var h204 = history(204, 101, DEC8, 14, UserStatus.SUSPENDED, DEC1, null);
        var h205 = history(205, 101, TODAY, 10, UserStatus.ACTIVE, DEC1, null);
        expect(resolver.resolve(u, DEC8, TODAY, List.of(h205, h202, h201, h203), List.of()),
                Decision.TARGET, Basis.HISTORY, Set.of(), null, h203);
        expect(resolver.resolve(u, DEC8, TODAY, List.of(h204, h201, h203, h202, h205), List.of()),
                Decision.OUTSIDE_TARGET, Basis.HISTORY, Set.of(Reason.NON_ACTIVE), null, h204);
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, DEC8, TODAY,
                List.of(h203, h203), List.of()));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, DEC8, TODAY,
                Arrays.asList(h203, null), List.of()));
    }
    @Test void imp06T14HistoricalNotCurrent() {
        var u = user(101, UserStatus.ENDED, DEC1, DEC9);
        var active = history(201, 101, DEC1, 9, UserStatus.ACTIVE, DEC1, null);
        var end = history(205, 101, TODAY, 10, UserStatus.ENDED, DEC1, DEC9);
        expect(resolver.resolve(u, DEC8, TODAY, List.of(end, active), List.of()), Decision.TARGET,
                Basis.HISTORY, Set.of(), null, active);
        // Today uses current facts, even if the latest history differs.
        expect(resolver.resolve(u, TODAY, TODAY, List.of(active), List.of()), Decision.OUTSIDE_TARGET,
                Basis.CURRENT, Set.of(Reason.NON_ACTIVE, Reason.OUTSIDE_ENROLLMENT), null, null);
        var suspended = history(202, 101, DEC8, 10, UserStatus.SUSPENDED, DEC1, null);
        expect(resolver.resolve(user(101, UserStatus.ACTIVE, DEC1, null), DEC8, TODAY,
                List.of(active, suspended), List.of()), Decision.OUTSIDE_TARGET, Basis.HISTORY,
                Set.of(Reason.NON_ACTIVE), null, suspended);
    }
    @Test void imp06T15DeletedExcluded() {
        var active = user(101, UserStatus.ACTIVE, DEC1, null);
        expect(today(active, row(14, 101, TODAY, true)), Decision.TARGET, Basis.CURRENT, Set.of(), null, null);
        var suspended = user(104, UserStatus.SUSPENDED, DEC1, null);
        expect(today(suspended, row(15, 104, TODAY, true)), Decision.OUTSIDE_TARGET,
                Basis.CURRENT, Set.of(Reason.NON_ACTIVE), null, null);
        expect(resolver.resolve(user(109, UserStatus.ACTIVE, DEC1, null), DEC8, TODAY, List.of(),
                List.of(row(16, 109, DEC8, true))), Decision.REVIEW_REQUIRED,
                Basis.HISTORY_UNKNOWN, Set.of(Reason.HISTORY_UNKNOWN), null, null);
    }
    @Test void imp06T16SelectOnlyActiveAndRejectInvalid() {
        var u = user(101, UserStatus.ACTIVE, DEC1, null);
        var d1 = row(17, 101, TODAY, true);
        var d2 = row(18, 101, TODAY, true);
        var a = row(19, 101, TODAY, false);
        expect(today(u, d1, a, d2), Decision.TARGET, Basis.CURRENT, Set.of(), a, null);
        expect(today(u, a, d2, d1), Decision.TARGET, Basis.CURRENT, Set.of(), a, null);
        assertThrows(IllegalArgumentException.class, () -> today(u, a, row(20, 101, TODAY, false)));
        assertThrows(IllegalArgumentException.class, () -> today(u, d1, d1));
        assertThrows(IllegalArgumentException.class, () -> today(u, row(21, 102, TODAY, false)));
        assertThrows(IllegalArgumentException.class, () -> today(u, row(22, 101, DEC8, true)));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, TODAY, TODAY, List.of(), Arrays.asList(a, null)));
        assertThrows(IllegalArgumentException.class, () -> row(0, 101, TODAY, false));
        assertThrows(IllegalArgumentException.class, () -> user(0, UserStatus.ACTIVE, DEC1, null));
        assertThrows(IllegalArgumentException.class, () -> user(101, UserStatus.ACTIVE, TODAY, DEC1));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, null, TODAY, List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, TODAY, TODAY, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve(u, TODAY, TODAY, List.of(), null));
    }
    @Test void imp06T17ReevaluateAfterDeletion() {
        var active = user(101, UserStatus.ACTIVE, DEC1, null);
        var a = row(23, 101, TODAY, false);
        expect(today(active, a), Decision.TARGET, Basis.CURRENT, Set.of(), a, null);
        expect(today(active, row(23, 101, TODAY, true)), Decision.TARGET, Basis.CURRENT, Set.of(), null, null);
        var suspended = user(104, UserStatus.SUSPENDED, DEC1, null);
        var b = row(24, 104, TODAY, false);
        expect(today(suspended, b), Decision.TARGET, Basis.CURRENT, Set.of(Reason.NON_ACTIVE), b, null);
        expect(today(suspended, row(24, 104, TODAY, true)), Decision.OUTSIDE_TARGET,
                Basis.CURRENT, Set.of(Reason.NON_ACTIVE), null, null);
        var unknown = user(109, UserStatus.ACTIVE, DEC1, null);
        var c = row(25, 109, DEC8, false);
        expect(resolver.resolve(unknown, DEC8, TODAY, List.of(), List.of(c)), Decision.TARGET,
                Basis.HISTORY_UNKNOWN, Set.of(Reason.HISTORY_UNKNOWN), c, null);
        expect(resolver.resolve(unknown, DEC8, TODAY, List.of(), List.of(row(25, 109, DEC8, true))),
                Decision.REVIEW_REQUIRED, Basis.HISTORY_UNKNOWN, Set.of(Reason.HISTORY_UNKNOWN), null, null);
    }
}
