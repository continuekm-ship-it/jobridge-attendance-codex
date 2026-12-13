package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;

import static jp.jobridge.attendance.service.UserInputPolicy.Result.INVALID_PERIOD;

/** Validated conditions for a normal attendance search. */
public record AttendanceSearchCriteria(LocalDate startDate, LocalDate endDate, String name, String kana) {
    private static final long MAX_INCLUSIVE_DAYS = 31;
    private static final UserInputPolicy USER_INPUT = new UserInputPolicy();

    public AttendanceSearchCriteria {
        if (startDate == null || endDate == null) {
            throw new IllegalArgumentException("INVALID_DATE");
        }
        long inclusiveDays = ChronoUnit.DAYS.between(startDate, endDate) + 1;
        if (inclusiveDays < 1 || inclusiveDays > MAX_INCLUSIVE_DAYS) {
            throw new IllegalArgumentException(INVALID_PERIOD.name());
        }
        // Both search filters use the optional text contract, including blank-to-null.
        name = USER_INPUT.normalizeKana(name);
        kana = USER_INPUT.normalizeKana(kana);
    }

    public static AttendanceSearchCriteria parse(String startDate, String endDate, String name, String kana) {
        return new AttendanceSearchCriteria(parseDate(startDate), parseDate(endDate), name, kana);
    }

    private static LocalDate parseDate(String value) {
        if (value == null) {
            throw new IllegalArgumentException("INVALID_DATE");
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException("INVALID_DATE");
        }
    }
}
