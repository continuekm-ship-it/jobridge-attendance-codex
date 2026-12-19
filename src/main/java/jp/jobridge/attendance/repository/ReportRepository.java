package jp.jobridge.attendance.repository;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ReportCriteria;

/** DB-free contract only. One successful short read-only RR snapshot, reauthorize current
 * staff in that snapshot, explicit columns/range/batched reads; no per-user SQL or write locks.
 * Return only after connection release; never substitute partial/failed reads with empty lists.
 * Supply every candidate user (including history-review users) exactly once, or the single
 * requested existing user even when no attendance exists. For a definitively nonexistent
 * requested user only, READY with empty users is permitted; incomplete acquisition is failure.
 * For each, supply all in-range
 * attendance (including deleted rows if fetched), sufficient effective history and schedules
 * (including latest before period), never replace missing historical data with current values.
 * Snapshot completeness/DB authorization/SQL and performance require later IT.
 */
public interface ReportRepository {
    record UserEvidence(User user, List<UserStatusHistory> histories, List<Attendance> attendances,
                        List<BaseSchedule> bases, List<DailySchedule> dailies) {
        public UserEvidence {
            Objects.requireNonNull(user);
            histories = List.copyOf(histories); attendances = List.copyOf(attendances);
            bases = List.copyOf(bases); dailies = List.copyOf(dailies);
        }
        @Override public String toString() { return "ReportUserEvidence[REDACTED]"; }
    }
    record Read(Status status, List<UserEvidence> users) {
        public Read {
            if (!AttendanceQueryRepository.validStatus(status)) throw new IllegalArgumentException("INVALID_REPORT_READ");
            users = List.copyOf(users);
            if (status != Status.READY && !users.isEmpty()) throw new IllegalArgumentException("FAILED_READ_WITH_DATA");
        }
        @Override public String toString() { return "ReportRead[REDACTED]"; }
    }
    Read read(StaffPrincipal actor, ReportCriteria criteria, LocalDate referenceDate, Instant requested);
}
