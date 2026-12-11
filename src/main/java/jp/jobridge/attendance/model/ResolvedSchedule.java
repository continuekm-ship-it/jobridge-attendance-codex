package jp.jobridge.attendance.model;

import java.time.LocalDate;
import java.time.LocalTime;

/** 解決結果。UNSETのみ予定ID・version・時刻がすべてnull。 */
public record ResolvedSchedule(long userId, LocalDate targetDate,
                               LocalTime startTime, LocalTime endTime, ScheduleSource source,
                               Long sourceScheduleId, Long sourceVersion) {
    public ResolvedSchedule {
        if (userId <= 0 || targetDate == null || source == null) {
            throw new IllegalArgumentException("INVALID_RESOLVED_SCHEDULE");
        }
        BaseSchedule.validateTimes(startTime, endTime);
        if (source == ScheduleSource.UNSET) {
            if (startTime != null || endTime != null || sourceScheduleId != null || sourceVersion != null) {
                throw new IllegalArgumentException("INVALID_UNSET_SCHEDULE");
            }
        } else if (sourceScheduleId == null || sourceScheduleId <= 0
                || sourceVersion == null || sourceVersion <= 0) {
            throw new IllegalArgumentException("INVALID_SCHEDULE_SOURCE");
        }
    }
}
