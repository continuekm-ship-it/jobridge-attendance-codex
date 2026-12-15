package jp.jobridge.attendance.repository;

import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceQueryCondition;

/** Read-only contract, no bean/SQL/connection. H03/05/06 are not implemented by this interface.
 * Reauthorize current staff (role, active, authVersion, forced PW) in the same read snapshot.
 * One short read-only RR snapshot per request; no write locks, no per-user SQL, explicit columns,
 * existing indexes, range/batched/streaming acquisition; return connection before returning result.
 * Never retain/call sink asynchronously; deliver on caller thread, each candidate exactly once,
 * in date DESC, kana NULL last ASC, user id ASC order; one candidate per user/date (active id unique).
 * Java's literal substring and ordering below are the DB-free reference; SQL collation equivalence
 * and efficient bounded reads require H03/05/06. Never apply pagination before Java filters.
 * Deliver all scope candidates, not just the requested page or matching filters. Single day:
 * include relevant users even without active attendance, including historical unknown review.
 * Range: only user/dates with active attendance. Incomplete: all prior dates with valid onsite/remote
 * start and missing end, irrespective of the 31 day window. Deleted rows are not candidates alone
 * except in single-day expansion. Any missing/partial read, malformed or duplicate source, or unsafe
 * closure must fail, never return READY with an incomplete stream. No fallback or writes.
 */
public interface AttendanceQueryRepository {
    record Candidate(User user, LocalDate date, List<UserStatusHistory> histories,
            List<Attendance> attendances, List<BaseSchedule> bases, List<DailySchedule> dailies) {
        public Candidate {
            Objects.requireNonNull(user); Objects.requireNonNull(date);
            histories=List.copyOf(histories); attendances=List.copyOf(attendances);
            bases=List.copyOf(bases); dailies=List.copyOf(dailies);
        }
        @Override public String toString(){return "QueryCandidate[REDACTED]";}
    }
    /** Failure may not include counts. READY dashboard requires all-history count (not today's). */
    record DashboardRead(Status status, Long pastIncompleteCount) {
        public DashboardRead {
            if (!validStatus(status) || (status == Status.READY) != (pastIncompleteCount != null)
                    || pastIncompleteCount != null && pastIncompleteCount < 0) throw new IllegalArgumentException("INVALID_DASHBOARD_READ");
        }
    }
    static boolean validStatus(Status s) {
        return s == Status.READY || s == Status.DENIED || s == Status.UNAVAILABLE || s == Status.INTERNAL_ERROR;
    }
    /** Candidate lists are scoped to the user and date; enough complete evidence for existing
     * resolvers (effective history including tie-breaks, selected schedules, active/deleted rows).
     * Do not use current state to fill missing historical evidence. Bounded per-candidate buffering;
     * completeness and uniqueness across the entire underlying read are repository obligations. */
    Status search(StaffPrincipal actor, AttendanceQueryCondition condition, LocalDate referenceDate,
                  Instant requested, Consumer<Candidate> sink);
    /** Today's candidates plus count of all past incomplete records in the SAME snapshot. */
    DashboardRead dashboard(StaffPrincipal actor, LocalDate referenceDate, Instant requested, Consumer<Candidate> sink);
}
