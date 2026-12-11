package jp.jobridge.attendance.model;

import java.time.LocalDate;
import java.time.LocalTime;

/** 日付別予定の不変値。片側・両側のnullを保持する。 */
public record DailySchedule(long id, long userId, LocalDate scheduleDate,
                            LocalTime startTime, LocalTime endTime, long updatedByStaffId,
                            long version, long createdAtEpochMs, long updatedAtEpochMs) {
    public DailySchedule {
        if (id <= 0 || userId <= 0 || scheduleDate == null || updatedByStaffId <= 0 || version <= 0) {
            throw new IllegalArgumentException("INVALID_DAILY_SCHEDULE");
        }
        BaseSchedule.validateTimes(startTime, endTime);
    }
}
