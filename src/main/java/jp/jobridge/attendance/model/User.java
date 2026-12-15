package jp.jobridge.attendance.model;

import java.time.LocalDate;

/** 保存済み利用者の不変値。保存・認可はこの型の責務ではない。 */
public record User(long id, String name, String nameKana, LocalDate enrollmentStartDate,
                   LocalDate enrollmentEndDate, UserStatus status, long version,
                   long createdAtEpochMs, long updatedAtEpochMs) {
    public User {
        if (id <= 0 || version <= 0 || name == null || enrollmentStartDate == null || status == null
                || (enrollmentEndDate != null && enrollmentEndDate.isBefore(enrollmentStartDate))
                || updatedAtEpochMs < createdAtEpochMs) {
            throw new IllegalArgumentException("INVALID_USER_ROW");
        }
    }
    @Override public String toString() { return "User[REDACTED]"; }
}
