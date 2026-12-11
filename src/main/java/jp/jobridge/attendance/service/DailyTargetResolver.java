package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;

/** One known user and one date. No DB, authorization, state derivation or aggregation. */
public final class DailyTargetResolver {
    public enum Decision { TARGET, OUTSIDE_TARGET, REVIEW_REQUIRED, FUTURE_DATE }
    public enum Basis { CURRENT, HISTORY, HISTORY_UNKNOWN, NOT_EVALUATED }
    public enum Reason { HISTORY_UNKNOWN, NON_ACTIVE, OUTSIDE_ENROLLMENT }

    public record CurrentUser(long userId, UserStatus status,
                              LocalDate enrollmentStartDate, LocalDate enrollmentEndDate) {
        public CurrentUser {
            if (userId <= 0 || status == null || enrollmentStartDate == null
                    || (enrollmentEndDate != null && enrollmentEndDate.isBefore(enrollmentStartDate))) {
                throw new IllegalArgumentException("INVALID_CURRENT_USER");
            }
        }
    }

    /** Minimal reference only; the caller retains the actual attendance row. */
    public record AttendanceRef(long id, long userId, LocalDate date, boolean deleted) {
        public AttendanceRef {
            if (id <= 0 || userId <= 0 || date == null) {
                throw new IllegalArgumentException("INVALID_ATTENDANCE_REFERENCE");
            }
        }
    }

    public record Evaluation(long userId, LocalDate targetDate, Decision decision,
                             Basis basis, Set<Reason> reasons,
                             Optional<AttendanceRef> activeAttendance,
                             Optional<UserStatusHistory> history) {
        public Evaluation {
            if (userId <= 0 || targetDate == null || decision == null || basis == null
                    || reasons == null || activeAttendance == null || history == null) {
                throw new IllegalArgumentException("INVALID_TARGET_RESULT");
            }
            reasons = Set.copyOf(reasons);
        }
        public boolean inconsistent() {
            return activeAttendance.isPresent() && !reasons.isEmpty();
        }
    }

    private final UserEnrollmentPolicy enrollmentPolicy = new UserEnrollmentPolicy();
    private final UserHistoryResolver historyResolver = new UserHistoryResolver();

    /** Caller supplies a known existing user, JST dates and complete successfully read lists.
     * Attendance rows must be scoped to that user/date, including any deleted rows.
     * Do not pass empty lists as a substitute for a failed read. */
    public Evaluation resolve(CurrentUser user, LocalDate targetDate, LocalDate referenceDate,
                              List<UserStatusHistory> histories, List<AttendanceRef> attendances) {
        if (user == null || targetDate == null || referenceDate == null
                || histories == null || attendances == null) {
            throw new IllegalArgumentException("INVALID_TARGET_QUERY");
        }
        Set<Long> ids = new HashSet<>();
        AttendanceRef active = null;
        for (AttendanceRef row : attendances) {
            if (row == null || !ids.add(row.id()) || row.userId() != user.userId()
                    || !row.date().equals(targetDate)) {
                throw new IllegalArgumentException("INVALID_ATTENDANCE_LIST");
            }
            if (!row.deleted()) {
                if (active != null) throw new IllegalArgumentException("DUPLICATE_ACTIVE_ATTENDANCE");
                active = row;
            }
        }
        Optional<AttendanceRef> selected = Optional.ofNullable(active);
        // The existing resolver also rejects malformed history lists; never silently treat these as unknown.
        Optional<UserStatusHistory> resolved = historyResolver.resolveForDate(user.userId(), targetDate, histories);
        if (targetDate.isAfter(referenceDate)) {
            if (active != null) throw new IllegalArgumentException("FUTURE_ACTIVE_ATTENDANCE");
            return new Evaluation(user.userId(), targetDate, Decision.FUTURE_DATE,
                    Basis.NOT_EVALUATED, Set.of(), selected, Optional.empty());
        }
        EnumSet<Reason> reasons = EnumSet.noneOf(Reason.class);
        Basis basis;
        Optional<UserStatusHistory> evidence = Optional.empty();
        if (targetDate.equals(referenceDate)) {
            basis = Basis.CURRENT;
            assess(user.status(), user.enrollmentStartDate(), user.enrollmentEndDate(), targetDate, reasons);
        } else if (resolved.isEmpty()) {
            basis = Basis.HISTORY_UNKNOWN;
            reasons.add(Reason.HISTORY_UNKNOWN);
        } else {
            basis = Basis.HISTORY;
            evidence = resolved;
            UserStatusHistory h = resolved.orElseThrow();
            assess(h.status(), h.enrollmentStartDate(), h.enrollmentEndDate(), targetDate, reasons);
        }
        Decision decision = active != null || reasons.isEmpty() ? Decision.TARGET
                : reasons.contains(Reason.HISTORY_UNKNOWN) ? Decision.REVIEW_REQUIRED : Decision.OUTSIDE_TARGET;
        return new Evaluation(user.userId(), targetDate, decision, basis, reasons, selected, evidence);
    }

    private void assess(UserStatus status, LocalDate start, LocalDate end, LocalDate target,
                        EnumSet<Reason> reasons) {
        if (status != UserStatus.ACTIVE) reasons.add(Reason.NON_ACTIVE);
        if (!enrollmentPolicy.isWithinEnrollmentPeriod(start, end, target)) {
            reasons.add(Reason.OUTSIDE_ENROLLMENT);
        }
    }
}
