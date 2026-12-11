package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import jp.jobridge.attendance.model.AttendanceMetrics;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.service.DailyAttendanceCounter.Entry;
import jp.jobridge.attendance.service.DailyTargetResolver.*;
import static jp.jobridge.attendance.model.AttendanceMetrics.Status.*;

/** Pure period aggregation. Caller supplies a complete successful same-snapshot read. */
public final class AttendanceAggregationService {
    /** Raw seconds are retained: displayed minutes must never be added together. */
    public record AggregateMetrics(long onsiteDays, long remoteDays, long absentDays,
            long lateCount, long earlyCount, long lateMinutes, long earlyMinutes,
            long onsiteSeconds, long remoteSeconds, long usageUnconfirmed,
            long lateUndeterminable, long earlyUndeterminable,
            long earlyScheduleOnly, long earlyActualOnly, long earlyBothMissing) {
        public AggregateMetrics {
            for (long n : new long[]{onsiteDays, remoteDays, absentDays, lateCount, earlyCount,
                    lateMinutes, earlyMinutes, onsiteSeconds, remoteSeconds, usageUnconfirmed,
                    lateUndeterminable, earlyUndeterminable, earlyScheduleOnly, earlyActualOnly,
                    earlyBothMissing}) {
                if (n < 0) throw new IllegalArgumentException("NEGATIVE_AGGREGATE");
            }
            long visits = Math.addExact(onsiteDays, remoteDays);
            Math.addExact(onsiteSeconds, remoteSeconds);
            if (earlyUndeterminable != Math.addExact(Math.addExact(earlyScheduleOnly, earlyActualOnly), earlyBothMissing)
                    || usageUnconfirmed != Math.addExact(earlyActualOnly, earlyBothMissing)
                    || lateCount > visits || earlyCount > visits || usageUnconfirmed > visits
                    || lateUndeterminable > visits || earlyUndeterminable > visits
                    || Math.addExact(lateCount, lateUndeterminable) > visits
                    || Math.addExact(earlyCount, earlyUndeterminable) > visits
                    || lateMinutes < lateCount || earlyMinutes < earlyCount
                    || (lateCount == 0 && lateMinutes != 0) || (earlyCount == 0 && earlyMinutes != 0)) {
                throw new IllegalArgumentException("INCONSISTENT_AGGREGATE");
            }
        }
        public long usageDays() { return Math.addExact(onsiteDays, remoteDays); }
        public long onsiteMinutes() { return onsiteSeconds / 60; }
        public long remoteMinutes() { return remoteSeconds / 60; }
        public long totalSeconds() { return Math.addExact(onsiteSeconds, remoteSeconds); }
        public long totalMinutes() { return totalSeconds() / 60; }
    }
    public record UserAggregate(long userId, AggregateMetrics metrics) {}
    /** A history-only review or a warning on retained active attendance. */
    public record ReviewEntry(long userId, LocalDate date, Decision decision, Set<Reason> reasons) {
        public ReviewEntry { reasons = Set.copyOf(reasons); }
    }
    public record PeriodResult(LocalDate from, LocalDate to, LocalDate referenceDate,
            List<UserAggregate> users, AggregateMetrics facility, List<ReviewEntry> reviews) {
        public PeriodResult { users = List.copyOf(users); reviews = List.copyOf(reviews); }
    }

    private final AttendanceCalculator calculator = new AttendanceCalculator();

    /** One entry per candidate user/date, including non-target and future dates.
     * Completeness is checked for supplied users only; fetching and authorization remain external. */
    public PeriodResult aggregate(LocalDate from, LocalDate to, LocalDate referenceDate, List<Entry> entries) {
        AttendanceCalculator.requireDate(from);
        AttendanceCalculator.requireDate(to);
        AttendanceCalculator.requireDate(referenceDate);
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days < 1 || days > 366 || entries == null) throw new IllegalArgumentException("INVALID_PERIOD_QUERY");
        var groups = new TreeMap<Long, UserAccumulator>();
        Set<Long> attendanceIds = new HashSet<>();
        var reviews = new ArrayList<ReviewEntry>();
        var facility = new Accumulator();
        for (Entry entry : entries) {
            if (entry == null) throw new IllegalArgumentException("INVALID_PERIOD_ENTRY");
            Evaluation t = entry.target();
            LocalDate date = t.targetDate();
            if (date.isBefore(from) || date.isAfter(to)) throw new IllegalArgumentException("OUTSIDE_PERIOD");
            var group = groups.computeIfAbsent(t.userId(), ignored -> new UserAccumulator());
            if (!group.dates.add(date)) throw new IllegalArgumentException("DUPLICATE_USER_DATE");
            validateEvaluation(t, date, referenceDate);
            AttendanceRef selected = t.activeAttendance().orElse(null);
            var row = entry.attendance();
            if (selected == null ? row != null : row == null || !selected.equals(row.ref())) {
                throw new IllegalArgumentException("ATTENDANCE_SELECTION_MISMATCH");
            }
            if (selected != null && (selected.deleted() || selected.userId() != t.userId()
                    || !date.equals(selected.date()) || !attendanceIds.add(selected.id()))) {
                throw new IllegalArgumentException("INVALID_ACTIVE_ATTENDANCE");
            }
            if (t.decision() == Decision.REVIEW_REQUIRED || t.inconsistent()) {
                reviews.add(new ReviewEntry(t.userId(), date, t.decision(), t.reasons()));
            }
            if (t.decision() != Decision.TARGET) continue;
            group.included = true;
            if (row == null) continue;
            AttendanceMetrics metrics = calculator.calculate(row.type(), date, row.plannedStart(),
                    row.plannedEnd(), row.actualStart(), row.actualEnd());
            group.metrics.add(row.type(), metrics);
            facility.add(row.type(), metrics);
        }
        var users = new ArrayList<UserAggregate>();
        for (var item : groups.entrySet()) {
            var group = item.getValue();
            if (group.dates.size() != days) throw new IllegalArgumentException("INCOMPLETE_USER_DATES");
            if (group.included) users.add(new UserAggregate(item.getKey(), group.metrics.finish()));
        }
        reviews.sort(Comparator.comparingLong(ReviewEntry::userId).thenComparing(ReviewEntry::date));
        return new PeriodResult(from, to, referenceDate, users, facility.finish(), reviews);
    }

    /** Structural validation of the existing evaluation; no enrollment/history re-resolution. */
    private static void validateEvaluation(Evaluation t, LocalDate date, LocalDate referenceDate) {
        if (date.isAfter(referenceDate)) {
            if (t.decision() != Decision.FUTURE_DATE || t.basis() != Basis.NOT_EVALUATED
                    || t.history().isPresent() || t.activeAttendance().isPresent() || !t.reasons().isEmpty()) {
                throw new IllegalArgumentException("INVALID_FUTURE_EVIDENCE");
            }
            return;
        }
        boolean unknown = t.reasons().contains(Reason.HISTORY_UNKNOWN);
        if (t.decision() == Decision.FUTURE_DATE || t.basis() == Basis.NOT_EVALUATED
                || (date.equals(referenceDate) != (t.basis() == Basis.CURRENT))) {
            throw new IllegalArgumentException("INVALID_TARGET_BASIS");
        }
        if (t.basis() == Basis.HISTORY) {
            var history = t.history().orElseThrow(() -> new IllegalArgumentException("MISSING_HISTORY_EVIDENCE"));
            if (history.userId() != t.userId() || history.effectiveFromDate().isAfter(date) || unknown) {
                throw new IllegalArgumentException("INVALID_HISTORY_EVIDENCE");
            }
        } else if (t.history().isPresent()
                || (t.basis() == Basis.HISTORY_UNKNOWN ? !t.reasons().equals(Set.of(Reason.HISTORY_UNKNOWN)) : unknown)) {
            throw new IllegalArgumentException("INVALID_TARGET_EVIDENCE");
        }
        Decision expected = t.activeAttendance().isPresent() || t.reasons().isEmpty() ? Decision.TARGET
                : unknown ? Decision.REVIEW_REQUIRED : Decision.OUTSIDE_TARGET;
        if (t.decision() != expected) throw new IllegalArgumentException("INVALID_TARGET_DECISION");
    }
    private static final class UserAccumulator {
        final Set<LocalDate> dates = new HashSet<>();
        final Accumulator metrics = new Accumulator();
        boolean included;
    }
    private static final class Accumulator {
        long onsite, remote, absent, lateCount, earlyCount, lateMinutes, earlyMinutes;
        long onsiteSeconds, remoteSeconds, unconfirmed, lateUnknown, earlyUnknown;
        long scheduleOnly, actualOnly, bothMissing;
        void add(AttendanceType type, AttendanceMetrics m) {
            switch (type) {
                case ONSITE -> onsite = Math.incrementExact(onsite);
                case REMOTE -> remote = Math.incrementExact(remote);
                case ABSENT -> { absent = Math.incrementExact(absent); return; }
            }
            var l = m.lateMinutes(); var e = m.earlyMinutes(); var u = m.usageSeconds();
            if (l.status() == DETERMINED) {
                lateMinutes = Math.addExact(lateMinutes, l.value());
                if (l.value() > 0) lateCount = Math.incrementExact(lateCount);
            } else if (l.missingSchedule()) lateUnknown = Math.incrementExact(lateUnknown);
            if (e.status() == DETERMINED) {
                earlyMinutes = Math.addExact(earlyMinutes, e.value());
                if (e.value() > 0) earlyCount = Math.incrementExact(earlyCount);
            } else if (e.missingSchedule() || e.missingActual()) {
                earlyUnknown = Math.incrementExact(earlyUnknown);
                if (e.missingSchedule() && e.missingActual()) bothMissing = Math.incrementExact(bothMissing);
                else if (e.missingSchedule()) scheduleOnly = Math.incrementExact(scheduleOnly);
                else actualOnly = Math.incrementExact(actualOnly);
            }
            if (u.status() == DETERMINED) {
                if (type == AttendanceType.ONSITE) onsiteSeconds = Math.addExact(onsiteSeconds, u.value());
                else remoteSeconds = Math.addExact(remoteSeconds, u.value());
            } else if (u.missingActual()) unconfirmed = Math.incrementExact(unconfirmed);
        }
        AggregateMetrics finish() {
            return new AggregateMetrics(onsite, remote, absent, lateCount, earlyCount, lateMinutes,
                    earlyMinutes, onsiteSeconds, remoteSeconds, unconfirmed, lateUnknown, earlyUnknown,
                    scheduleOnly, actualOnly, bothMissing);
        }
    }
}
