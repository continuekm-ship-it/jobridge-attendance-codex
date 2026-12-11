package jp.jobridge.attendance.service;

import java.time.*;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.AttendanceMetrics;
import jp.jobridge.attendance.model.AttendanceMetrics.Metric;

/** 保存済み予定による計算のみ。予定再解決、保存、認証、Clock取得なし。 */
public final class AttendanceCalculator {
    static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final ScheduleInputPolicy schedules = new ScheduleInputPolicy();

    public AttendanceMetrics calculate(AttendanceType type, LocalDate date, LocalTime plannedStart,
                                       LocalTime plannedEnd, Long actualStart, Long actualEnd) {
        requireDate(date);
        var range = schedules.validateTimeRange(plannedStart, plannedEnd);
        if (range != ScheduleInputPolicy.Result.VALID && range != ScheduleInputPolicy.Result.WARNING_SAME_TIME)
            throw new IllegalArgumentException("INVALID_PLANNED_RANGE");
        validateActualShape(type, date, actualStart, actualEnd);
        if (type == AttendanceType.ABSENT) {
            return new AttendanceMetrics(Metric.notApplicable(), Metric.notApplicable(), Metric.notApplicable());
        }
        LocalTime start = timeOnDate(date, actualStart);
        LocalTime end = timeOnDate(date, actualEnd);
        Metric late = plannedStart == null ? Metric.missing(true, false)
                : Metric.determined(Math.max(0, minute(start) - minute(plannedStart)));
        Metric early = plannedEnd == null || end == null ? Metric.missing(plannedEnd == null, end == null)
                : Metric.determined(Math.max(0, minute(plannedEnd) - minute(end)));
        Metric usage = actualEnd == null ? Metric.missing(false, true)
                : Metric.determined(Math.subtractExact(actualEnd, actualStart));
        return new AttendanceMetrics(late, early, usage);
    }
    static void requireDate(LocalDate date) {
        if (date == null || date.getYear() < 1000 || date.getYear() > 9999)
            throw new IllegalArgumentException("INVALID_DATE");
    }
    static LocalTime timeOnDate(LocalDate date, Long epoch) {
        if (epoch == null) return null;
        try {
            ZonedDateTime value = Instant.ofEpochSecond(epoch).atZone(JST);
            if (!value.toLocalDate().equals(date)) throw new IllegalArgumentException("OUTSIDE_JST_DATE");
            return value.toLocalTime();
        } catch (DateTimeException ex) { throw new IllegalArgumentException("INVALID_EPOCH_SECOND"); }
    }
    static void validateActualShape(AttendanceType type, LocalDate date, Long start, Long end) {
        requireDate(date);
        if (type == null) throw new IllegalArgumentException("REQUIRED_TYPE");
        if (type == AttendanceType.ABSENT) {
            if (start != null || end != null) throw new IllegalArgumentException("ABSENT_ACTUAL");
            return;
        }
        if (start == null) throw new IllegalArgumentException("REQUIRED_START");
        timeOnDate(date, start); timeOnDate(date, end);
        if (end != null && end < start) throw new IllegalArgumentException("REVERSED_ACTUAL");
    }
    private static int minute(LocalTime value) { return value.toSecondOfDay() / 60; }
}
