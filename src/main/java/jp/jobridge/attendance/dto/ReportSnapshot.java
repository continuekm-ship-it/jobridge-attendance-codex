package jp.jobridge.attendance.dto;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.service.AttendanceAggregationService.*;
import jp.jobridge.attendance.service.DailyAttendanceCounter.Counts;
import jp.jobridge.attendance.service.ReportCriteria;

/** Obtained time denotes completed snapshot acquisition, not a DB commit timestamp.
 * Totals are scoped to criteria; for an individual request they are NOT facility-wide totals. */
public record ReportSnapshot(Status status, ReportCriteria criteria, LocalDate referenceDate,
        Instant obtainedAt, PeriodResult aggregate, List<UserSummary> users,
        List<DailyReportRow> dailyRows, Counts dayCounts) {
    public record UserSummary(long userId, String userName, AggregateMetrics metrics) {
        @Override public String toString() { return "ReportUserSummary[REDACTED]"; }
    }
    public ReportSnapshot {
        Objects.requireNonNull(status); users = List.copyOf(users); dailyRows = List.copyOf(dailyRows);
        if (status == Status.READY) {
            Objects.requireNonNull(criteria); Objects.requireNonNull(referenceDate);
            Objects.requireNonNull(obtainedAt); Objects.requireNonNull(aggregate);
            if (!criteria.from().equals(aggregate.from()) || !criteria.to().equals(aggregate.to())
                    || !referenceDate.equals(aggregate.referenceDate())
                    || users.size() != aggregate.users().size()
                    || (criteria.singleDay() && !criteria.from().isAfter(referenceDate)) != (dayCounts != null)
                    || (criteria.userId() == null ? !dailyRows.isEmpty()
                        : dailyRows.size() != java.time.temporal.ChronoUnit.DAYS.between(criteria.from(), criteria.to()) + 1))
                throw new IllegalArgumentException("INCONSISTENT_REPORT_SNAPSHOT");
        } else if (criteria != null || referenceDate != null || obtainedAt != null || aggregate != null
                || !users.isEmpty() || !dailyRows.isEmpty() || dayCounts != null) {
            throw new IllegalArgumentException("FAILED_REPORT_WITH_DATA");
        }
    }
    public static ReportSnapshot failure(Status status) {
        if (status == Status.READY) throw new IllegalArgumentException("INVALID_FAILURE_STATUS");
        return new ReportSnapshot(status, null, null, null, null, List.of(), List.of(), null);
    }
    @Override public String toString() { return "ReportSnapshot[REDACTED]"; }
}
