package jp.jobridge.attendance.dto;

import java.time.LocalDate;
import java.util.*;
import jp.jobridge.attendance.model.ResolvedSchedule;
import jp.jobridge.attendance.service.DailyTargetResolver.*;

/** One calendar date. Saved facts remain in view; a reference plan is never saved evidence.
 * Reference plans are resolved from retained schedules, not guaranteed historic reconstruction. */
public record DailyReportRow(long userId, String userName, LocalDate date, Decision decision,
        Basis basis, Set<Reason> reasons, AttendanceSearchRow view, ResolvedSchedule referenceSchedule) {
    public DailyReportRow {
        if (userId <= 0 || userName == null || date == null || decision == null || basis == null || reasons == null)
            throw new IllegalArgumentException("INVALID_DAILY_REPORT_ROW");
        reasons = Set.copyOf(reasons);
        if ((decision == Decision.TARGET || decision == Decision.REVIEW_REQUIRED) != (view != null)
                || view != null && (view.userId() != userId || !date.equals(view.date())
                || view.decision() != decision || !view.reasons().equals(reasons) || !userName.equals(view.userName()))
                || view != null && view.attendanceId() != null && referenceSchedule != null
                || referenceSchedule != null && (referenceSchedule.userId() != userId || !date.equals(referenceSchedule.targetDate())))
            throw new IllegalArgumentException("INCONSISTENT_DAILY_REPORT_ROW");
    }
    public boolean hasAttendance() { return view != null && view.attendanceId() != null; }
    @Override public String toString() { return "DailyReportRow[REDACTED]"; }
}
