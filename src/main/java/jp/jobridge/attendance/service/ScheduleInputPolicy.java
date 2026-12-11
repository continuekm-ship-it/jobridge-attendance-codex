package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.time.LocalTime;

/** DB非依存の予定入力検証。操作当日は呼出元がJST基準で渡す。 */
public final class ScheduleInputPolicy {
    public enum Result { VALID, REQUIRED, PAST_DATE, OUTSIDE_ENROLLMENT, INVALID_TIME, INVALID_RANGE, WARNING_SAME_TIME }

    private final UserEnrollmentPolicy enrollmentPolicy = new UserEnrollmentPolicy();

    public Result validateScheduleDate(LocalDate targetDate, LocalDate operationDate) {
        if (targetDate == null || operationDate == null) return Result.REQUIRED;
        return targetDate.isBefore(operationDate) ? Result.PAST_DATE : Result.VALID;
    }

    public Result validateEnrollmentPeriod(LocalDate startDate, LocalDate endDate, LocalDate targetDate) {
        return enrollmentPolicy.isWithinEnrollmentPeriod(startDate, endDate, targetDate)
                ? Result.VALID : Result.OUTSIDE_ENROLLMENT;
    }

    /** null/空文字は未設定。空白だけを含む非空文字列は形式不正として扱う案。 */
    public LocalTime parseTime(String value) {
        if (value == null || value.isEmpty()) return null;
        if (!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) {
            throw new IllegalArgumentException("INVALID_TIME_FORMAT");
        }
        return LocalTime.of(Integer.parseInt(value.substring(0, 2)), Integer.parseInt(value.substring(3, 5)));
    }

    /** WARNING_SAME_TIMEは保存許可ではない。確認・保存契約は後続。 */
    public Result validateTimeRange(LocalTime start, LocalTime end) {
        if ((start != null && (start.getSecond() != 0 || start.getNano() != 0))
                || (end != null && (end.getSecond() != 0 || end.getNano() != 0))) return Result.INVALID_TIME;
        if (start == null || end == null) return Result.VALID;
        if (start.isAfter(end)) return Result.INVALID_RANGE;
        if (start.equals(end)) return Result.WARNING_SAME_TIME;
        return Result.VALID;
    }
}
