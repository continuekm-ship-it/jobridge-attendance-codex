package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import jp.jobridge.attendance.model.AttendanceMetrics;
import jp.jobridge.attendance.model.AttendanceState;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.service.DailyTargetResolver.AttendanceRef;
import jp.jobridge.attendance.service.DailyTargetResolver.Basis;
import jp.jobridge.attendance.service.DailyTargetResolver.Decision;
import jp.jobridge.attendance.service.DailyTargetResolver.Evaluation;
import jp.jobridge.attendance.service.DailyTargetResolver.Reason;
import static jp.jobridge.attendance.model.AttendanceMetrics.Status.*;

/** One day, common dashboard/report counting. No fetching, authorization or history re-resolution. */
public final class DailyAttendanceCounter {
    /** Saved attendance snapshot corresponding exactly to the selected active reference. */
    public record AttendanceRow(AttendanceRef ref, AttendanceType type,
                                LocalTime plannedStart, LocalTime plannedEnd,
                                Long actualStart, Long actualEnd) {
        public AttendanceRow {
            if (ref == null || type == null) throw new IllegalArgumentException("INVALID_ATTENDANCE_ROW");
        }
    }
    /** attendance is null only when the evaluation has no selected active attendance. */
    public record Entry(Evaluation target, AttendanceRow attendance) {
        public Entry {
            if (target == null) throw new IllegalArgumentException("REQUIRED_TARGET_EVALUATION");
        }
    }
    /** Early status buckets are disjoint; the two missing-fact counts may overlap. */
    public record Counts(int target, int onsite, int remote, int absent, int unconfirmed,
                         int late, int early, int lateUndeterminable, int earlyUndeterminable,
                         int earlyUnconfirmed, int earlyMissingSchedule, int earlyMissingActual,
                         int earlyBothMissing, int historyReview, int inconsistent, int endMissing) {}

    private final AttendanceStateResolver stateResolver = new AttendanceStateResolver();
    private final AttendanceCalculator calculator = new AttendanceCalculator();

    /** Caller supplies a complete successfully fetched, same-snapshot list, one entry per user.
     * This method cannot distinguish a failed read from an incorrectly supplied empty list. */
    public Counts count(LocalDate date, LocalDate referenceDate, List<Entry> entries) {
        AttendanceCalculator.requireDate(date);
        AttendanceCalculator.requireDate(referenceDate);
        if (date.isAfter(referenceDate) || entries == null) {
            throw new IllegalArgumentException("INVALID_DAILY_COUNT_QUERY");
        }
        Set<Long> users = new HashSet<>();
        Set<Long> attendanceIds = new HashSet<>();
        int onsite = 0, remote = 0, absent = 0, unconfirmed = 0;
        int late = 0, early = 0, lateUnknown = 0, earlyUnknown = 0, earlyPending = 0;
        int missingSchedule = 0, missingActual = 0, bothMissing = 0;
        int historyReview = 0, inconsistent = 0, endMissing = 0;
        for (Entry entry : entries) {
            if (entry == null) throw new IllegalArgumentException("INVALID_DAILY_COUNT_ENTRY");
            Evaluation target = entry.target();
            if (!date.equals(target.targetDate()) || !users.add(target.userId())) {
                throw new IllegalArgumentException("DUPLICATE_USER_OR_WRONG_DATE");
            }
            validateEvaluation(target, date, referenceDate);
            AttendanceRef selected = target.activeAttendance().orElse(null);
            AttendanceRow row = entry.attendance();
            if (selected == null ? row != null : row == null || !selected.equals(row.ref())) {
                throw new IllegalArgumentException("ATTENDANCE_SELECTION_MISMATCH");
            }
            if (selected != null && (selected.deleted() || selected.userId() != target.userId()
                    || !date.equals(selected.date()) || !attendanceIds.add(selected.id()))) {
                throw new IllegalArgumentException("INVALID_ACTIVE_ATTENDANCE");
            }
            if (target.decision() == Decision.REVIEW_REQUIRED) {
                historyReview++;
                continue;
            }
            if (target.decision() == Decision.OUTSIDE_TARGET) continue;
            if (row == null) {
                if (stateResolver.resolve(date, referenceDate, true, null, null, null, false)
                        != AttendanceState.UNCONFIRMED) throw new IllegalStateException("INVALID_UNCONFIRMED_STATE");
                unconfirmed++;
                continue;
            }
            if (target.inconsistent()) inconsistent++;
            AttendanceState state = stateResolver.resolve(date, referenceDate, true, row.type(),
                    row.actualStart(), row.actualEnd(), row.ref().deleted());
            switch (state) {
                case ONSITE_IN_PROGRESS, ONSITE_FINISHED -> onsite++;
                case REMOTE_IN_PROGRESS, REMOTE_FINISHED -> remote++;
                case ABSENT -> absent++;
                case END_MISSING -> {
                    endMissing++;
                    if (row.type() == AttendanceType.ONSITE) onsite++;
                    else if (row.type() == AttendanceType.REMOTE) remote++;
                    else throw new IllegalStateException("INVALID_END_MISSING_TYPE");
                }
                default -> throw new IllegalStateException("INVALID_ACTIVE_ATTENDANCE_STATE");
            }
            AttendanceMetrics metrics = calculator.calculate(row.type(), date, row.plannedStart(),
                    row.plannedEnd(), row.actualStart(), row.actualEnd());
            var l = metrics.lateMinutes();
            var e = metrics.earlyMinutes();
            if (l.status() == DETERMINED && l.value() > 0) late++;
            if (l.status() == UNDETERMINABLE) lateUnknown++;
            if (e.status() == DETERMINED && e.value() > 0) early++;
            if (e.status() == UNDETERMINABLE) earlyUnknown++;
            if (e.status() == UNCONFIRMED) earlyPending++;
            if (e.missingSchedule()) missingSchedule++;
            if (e.missingActual()) missingActual++;
            if (e.missingSchedule() && e.missingActual()) bothMissing++;
        }
        return new Counts(onsite + remote + absent + unconfirmed, onsite, remote, absent, unconfirmed,
                late, early, lateUnknown, earlyUnknown, earlyPending, missingSchedule, missingActual,
                bothMissing, historyReview, inconsistent, endMissing);
    }

    /** Validate the structural contract, not the original enrollment calculation. */
    private static void validateEvaluation(Evaluation t, LocalDate date, LocalDate referenceDate) {
        boolean hasActive = t.activeAttendance().isPresent();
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
        Decision expected = hasActive || t.reasons().isEmpty() ? Decision.TARGET
                : unknown ? Decision.REVIEW_REQUIRED : Decision.OUTSIDE_TARGET;
        if (t.decision() != expected) throw new IllegalArgumentException("INVALID_TARGET_DECISION");
    }
}
