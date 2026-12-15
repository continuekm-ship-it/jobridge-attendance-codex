package jp.jobridge.attendance.dto;

import java.time.*;
import java.util.Objects;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.service.DailyAttendanceCounter.Counts;

/** A successful same-snapshot day count and separate all-past incomplete count. */
public record DashboardSnapshot(Status status, LocalDate referenceDate, Instant asOf, Counts counts, Long pastIncompleteCount) {
    public DashboardSnapshot {
        Objects.requireNonNull(status);
        if(status==Status.READY ? referenceDate==null || asOf==null || counts==null || pastIncompleteCount==null || pastIncompleteCount<0
                : referenceDate!=null || asOf!=null || counts!=null || pastIncompleteCount!=null)
            throw new IllegalArgumentException("INVALID_DASHBOARD_SNAPSHOT");
    }
    public static DashboardSnapshot failure(Status status){return new DashboardSnapshot(status,null,null,null,null);}
}
