package jp.jobridge.attendance.service;

import java.time.*;
import java.time.temporal.ChronoUnit;

/** Inclusive period; independent of the IMP-06 search/page limit. */
public record ReportCriteria(LocalDate from, LocalDate to, Long userId) {
    public ReportCriteria {
        AttendanceCalculator.requireDate(from);
        AttendanceCalculator.requireDate(to);
        long days = ChronoUnit.DAYS.between(from, to) + 1;
        if (days < 1 || days > 366 || userId != null && userId <= 0)
            throw new IllegalArgumentException("INVALID_REPORT_CRITERIA");
    }
    public static ReportCriteria monthly(YearMonth month, Long userId) {
        if (month == null) throw new IllegalArgumentException("REQUIRED_MONTH");
        return new ReportCriteria(month.atDay(1), month.atEndOfMonth(), userId);
    }
    public boolean contains(LocalDate date) {
        return date != null && !date.isBefore(from) && !date.isAfter(to);
    }
    public boolean singleDay() { return from.equals(to); }
}
