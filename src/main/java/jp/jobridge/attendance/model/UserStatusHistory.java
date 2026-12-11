package jp.jobridge.attendance.model;

import java.time.LocalDate;

/** 在籍履歴の不変値。記録時刻はepochミリ秒。 */
public record UserStatusHistory(
        long id, long userId, LocalDate effectiveFromDate, UserStatus status,
        LocalDate enrollmentStartDate, LocalDate enrollmentEndDate,
        long recordedByStaffId, long recordedAtEpochMs) {
    public UserStatusHistory {
        if (id <= 0 || userId <= 0 || recordedByStaffId <= 0
                || effectiveFromDate == null || status == null || enrollmentStartDate == null
                || (enrollmentEndDate != null && enrollmentEndDate.isBefore(enrollmentStartDate))) {
            throw new IllegalArgumentException("INVALID_USER_STATUS_HISTORY");
        }
    }
}
