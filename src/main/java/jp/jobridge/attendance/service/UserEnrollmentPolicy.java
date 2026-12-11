package jp.jobridge.attendance.service;

import java.time.LocalDate;
import jp.jobridge.attendance.model.UserStatus;

/** DB非依存の在籍期間・新規QR打刻の在籍条件判定。 */
public final class UserEnrollmentPolicy {
    private final UserInputPolicy inputPolicy = new UserInputPolicy();

    /** 利用期間の両端を含む。欠損・逆転した期間は成立しない。 */
    public boolean isWithinEnrollmentPeriod(LocalDate startDate, LocalDate endDate, LocalDate targetDate) {
        return targetDate != null
                && inputPolicy.validatePeriod(startDate, endDate) == UserInputPolicy.Result.VALID
                && !targetDate.isBefore(startDate)
                && (endDate == null || !targetDate.isAfter(endDate));
    }

    /** 在籍条件のみ。QR資格の有効性・端末認証・保存処理を代替しない。 */
    public boolean isEligibleForQr(UserStatus status, LocalDate startDate, LocalDate endDate, LocalDate targetDate) {
        return status == UserStatus.ACTIVE && isWithinEnrollmentPeriod(startDate, endDate, targetDate);
    }
}
