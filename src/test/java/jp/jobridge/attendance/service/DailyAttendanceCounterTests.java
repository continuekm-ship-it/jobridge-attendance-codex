package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.model.AttendanceType.*;
import static jp.jobridge.attendance.service.DailyAttendanceCounter.*;
import static jp.jobridge.attendance.service.DailyTargetResolver.*;
import static org.junit.jupiter.api.Assertions.*;

class DailyAttendanceCounterTests {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final LocalDate PAST = TODAY.minusDays(2);
    private static final LocalDate START = TODAY.withDayOfMonth(1);
    private static final LocalTime PLAN_START = LocalTime.of(9, 0);
    private static final LocalTime PLAN_END = LocalTime.of(15, 0);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final DailyAttendanceCounter counter = new DailyAttendanceCounter();
    private final DailyTargetResolver resolver = new DailyTargetResolver();

    private static Long seconds(LocalDate day, LocalTime time) {
        return time == null ? null : day.atTime(time).atZone(JST).toEpochSecond();
    }
    private static AttendanceRow row(long user, LocalDate day, AttendanceType type,
                                     LocalTime startPlan, LocalTime endPlan, LocalTime start, LocalTime end) {
        return new AttendanceRow(new AttendanceRef(user + 1000, user, day, false), type,
                startPlan, endPlan, seconds(day, start), seconds(day, end));
    }
    private Entry entry(long user, LocalDate day, UserStatus status, boolean knownHistory, AttendanceRow row) {
        var current = new CurrentUser(user, status, START, null);
        List<UserStatusHistory> histories = knownHistory ? List.of(new UserStatusHistory(user + 2000,
                user, START, status, START, null, 1, START.atStartOfDay(JST).toInstant().toEpochMilli())) : List.of();
        return new Entry(resolver.resolve(current, day, TODAY, histories,
                row == null ? List.of() : List.of(row.ref())), row);
    }
    private Entry active(long user, LocalDate day, AttendanceType type, LocalTime start, LocalTime end) {
        return entry(user, day, UserStatus.ACTIVE, true, row(user, day, type, PLAN_START, PLAN_END, start, end));
    }
    private Entry noAttendance(long user, LocalDate day, UserStatus status, boolean known) {
        return entry(user, day, status, known, null);
    }
    private List<Entry> basicFixture(LocalDate day) {
        return List.of(active(101, day, ONSITE, LocalTime.of(9, 5), LocalTime.of(14, 55)),
                active(102, day, ONSITE, PLAN_START, null), active(103, day, REMOTE, PLAN_START, PLAN_END),
                active(104, day, REMOTE, PLAN_START, null), active(105, day, ABSENT, null, null),
                noAttendance(106, day, UserStatus.ACTIVE, true), noAttendance(107, day, UserStatus.ACTIVE, false));
    }

    @Test
    void imp06T02Imp07T01BasicExclusiveCounts() {
        Counts c = counter.count(PAST, TODAY, basicFixture(PAST));
        assertEquals(6, c.target());
        assertEquals(2, c.onsite()); assertEquals(2, c.remote());
        assertEquals(1, c.absent()); assertEquals(1, c.unconfirmed());
        assertEquals(c.target(), c.onsite() + c.remote() + c.absent() + c.unconfirmed());
        assertEquals(1, c.late()); assertEquals(1, c.early());
        assertEquals(1, c.historyReview()); assertEquals(2, c.endMissing());
    }

    @Test
    void imp06T03OnsiteInProgressFinishedAndMissingEnd() {
        var today = counter.count(TODAY, TODAY, List.of(active(101, TODAY, ONSITE, PLAN_START, null),
                active(102, TODAY, ONSITE, PLAN_START, PLAN_END)));
        assertEquals(2, today.onsite()); assertEquals(2, today.target());
        assertEquals(0, today.remote()); assertEquals(0, today.endMissing());
        var past = counter.count(PAST, TODAY, List.of(active(101, PAST, ONSITE, PLAN_START, null),
                active(102, PAST, ONSITE, PLAN_START, PLAN_END)));
        assertEquals(2, past.onsite()); assertEquals(1, past.endMissing()); assertEquals(0, past.remote());
    }

    @Test
    void imp06T04RemoteInProgressFinishedAndMissingEnd() {
        var today = counter.count(TODAY, TODAY, List.of(active(101, TODAY, REMOTE, PLAN_START, null),
                active(102, TODAY, REMOTE, PLAN_START, PLAN_END)));
        assertEquals(2, today.remote()); assertEquals(2, today.target());
        assertEquals(0, today.onsite()); assertEquals(0, today.endMissing());
        var past = counter.count(PAST, TODAY, List.of(active(101, PAST, REMOTE, PLAN_START, null),
                active(102, PAST, REMOTE, PLAN_START, PLAN_END)));
        assertEquals(2, past.remote()); assertEquals(1, past.endMissing()); assertEquals(0, past.onsite());
    }

    @Test
    void imp06T05AbsentUnconfirmedOutsideAndReview() {
        var actualUnknown = entry(105, PAST, UserStatus.ENDED, false,
                row(105, PAST, ABSENT, null, null, null, null));
        var nonActiveWithAttendance = entry(106, PAST, UserStatus.SUSPENDED, true,
                row(106, PAST, ONSITE, PLAN_START, PLAN_END, PLAN_START, PLAN_END));
        var c = counter.count(PAST, TODAY, List.of(active(101, PAST, ABSENT, null, null),
                noAttendance(102, PAST, UserStatus.ACTIVE, true),
                noAttendance(103, PAST, UserStatus.ENDED, true),
                noAttendance(104, PAST, UserStatus.ACTIVE, false), actualUnknown, nonActiveWithAttendance));
        assertEquals(4, c.target()); assertEquals(2, c.absent()); assertEquals(1, c.unconfirmed());
        assertEquals(1, c.onsite()); assertEquals(1, c.historyReview()); assertEquals(2, c.inconsistent());
        assertEquals(0, c.lateUndeterminable()); assertEquals(0, c.earlyUndeterminable());
        var deleted = new AttendanceRef(999, 107, PAST, true);
        var deletedOnly = resolver.resolve(new CurrentUser(107, UserStatus.ACTIVE, START, null), PAST, TODAY,
                List.of(new UserStatusHistory(900, 107, START, UserStatus.ACTIVE, START, null, 1, 0)), List.of(deleted));
        assertEquals(1, counter.count(PAST, TODAY, List.of(new Entry(deletedOnly, null))).unconfirmed());
    }

    @Test
    void imp06T06OverlappingAttributesAndMissingFacts() {
        var c = counter.count(TODAY, TODAY, List.of(
                active(101, TODAY, ONSITE, LocalTime.of(9, 1), LocalTime.of(14, 59)),
                active(102, TODAY, REMOTE, PLAN_START, PLAN_END),
                entry(103, TODAY, UserStatus.ACTIVE, true, row(103, TODAY, ONSITE, null, null, PLAN_START, null)),
                active(104, TODAY, REMOTE, PLAN_START, null),
                entry(105, TODAY, UserStatus.ACTIVE, true, row(105, TODAY, REMOTE, PLAN_START, null, PLAN_START, PLAN_END)),
                active(106, TODAY, ABSENT, null, null), noAttendance(107, TODAY, UserStatus.ACTIVE, true)));
        assertEquals(7, c.target()); assertEquals(1, c.late()); assertEquals(1, c.early());
        assertEquals(1, c.lateUndeterminable()); assertEquals(2, c.earlyUndeterminable());
        assertEquals(1, c.earlyUnconfirmed()); assertEquals(2, c.earlyMissingSchedule());
        assertEquals(2, c.earlyMissingActual()); assertEquals(1, c.earlyBothMissing());
        assertEquals(0, c.endMissing());
        assertEquals(7, c.onsite() + c.remote() + c.absent() + c.unconfirmed());
    }

    @Test
    void imp07T02SameCommonCalculation() {
        // Only the shared pure calculation is exercised here; actual consumers remain IT work.
        List<Entry> snapshot = basicFixture(PAST);
        Counts expected = new Counts(6, 2, 2, 1, 1, 1, 1, 0, 0, 2, 0, 2, 0, 1, 0, 2);
        assertEquals(expected, counter.count(PAST, TODAY, snapshot));
        assertEquals(expected, new DailyAttendanceCounter().count(PAST, TODAY, List.copyOf(snapshot)));
        assertEquals(expected, counter.count(PAST, TODAY, snapshot.reversed()));
    }

    @Test
    void imp07T03NormalEmptyAndInvalidInput() {
        Counts zero = new Counts(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        assertEquals(zero, counter.count(TODAY, TODAY, List.of()));
        assertEquals(zero, counter.count(TODAY, TODAY, List.of(noAttendance(101, TODAY, UserStatus.ENDED, true))));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, null));
        assertThrows(IllegalArgumentException.class, () -> counter.count(null, TODAY, List.of()));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY.plusDays(1), TODAY, List.of()));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, Arrays.asList((Entry)null)));
        var a = active(101, TODAY, ONSITE, PLAN_START, PLAN_END);
        var b = active(102, TODAY, REMOTE, PLAN_START, PLAN_END);
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(a, a)));
        assertThrows(IllegalArgumentException.class, () -> counter.count(PAST, TODAY, List.of(a)));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(a.target(), null))));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(a.target(), b.attendance()))));
        var wrongDate = row(101, PAST, ONSITE, PLAN_START, PLAN_END, PLAN_START, PLAN_END);
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(a.target(), wrongDate))));
        var deletedRef = new AttendanceRef(a.attendance().ref().id(), 101, TODAY, true);
        var deletedRow = new AttendanceRow(deletedRef, ONSITE, PLAN_START, PLAN_END, seconds(TODAY, PLAN_START), seconds(TODAY, PLAN_END));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(a.target(), deletedRow))));
        var forgedDeleted = new Evaluation(101, TODAY, Decision.TARGET, Basis.CURRENT, Set.of(), Optional.of(deletedRef), Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(forgedDeleted, deletedRow))));
        var falseTarget = new Evaluation(101, TODAY, Decision.OUTSIDE_TARGET, Basis.CURRENT, Set.of(), Optional.empty(), Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(falseTarget, null))));
        var invalidActual = new AttendanceRow(a.attendance().ref(), ONSITE, PLAN_START, PLAN_END, null, seconds(TODAY, PLAN_END));
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(new Entry(a.target(), invalidActual))));
        var duplicatedId = new AttendanceRef(a.attendance().ref().id(), 102, TODAY, false);
        var duplicateRow = new AttendanceRow(duplicatedId, REMOTE, PLAN_START, PLAN_END, seconds(TODAY, PLAN_START), seconds(TODAY, PLAN_END));
        var duplicateEntry = entry(102, TODAY, UserStatus.ACTIVE, true, duplicateRow);
        assertThrows(IllegalArgumentException.class, () -> counter.count(TODAY, TODAY, List.of(a, duplicateEntry)));
    }
}
