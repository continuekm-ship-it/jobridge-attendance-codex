package jp.jobridge.attendance.model;

import java.time.LocalDate;
import java.time.LocalTime;

/** 基本予定の不変値。時刻は分精度、nullは未設定。 */
public record BaseSchedule(long id, long userId, LocalDate effectiveFromDate,
                           LocalTime startTime, LocalTime endTime, long updatedByStaffId,
                           long version, long createdAtEpochMs, long updatedAtEpochMs) {
    public BaseSchedule {
        if (id <= 0 || userId <= 0 || effectiveFromDate == null || updatedByStaffId <= 0 || version <= 0) {
            throw new IllegalArgumentException("INVALID_BASE_SCHEDULE");
        }
        validateTimes(startTime, endTime);
    }

    // Model invariants shared by the three immutable schedule values.
    static void validateTimes(LocalTime start, LocalTime end) {
        if ((start != null && (start.getSecond() != 0 || start.getNano() != 0))
                || (end != null && (end.getSecond() != 0 || end.getNano() != 0))
                || (start != null && end != null && start.isAfter(end))) {
            throw new IllegalArgumentException("INVALID_SCHEDULE_TIMES");
        }
    }
}
