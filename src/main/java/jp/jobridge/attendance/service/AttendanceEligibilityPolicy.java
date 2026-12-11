package jp.jobridge.attendance.service;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;

/** 手動勤怠の在籍条件のみ。認証、確認の真正性、監査、保存は後続Service。 */
public final class AttendanceEligibilityPolicy {
    public enum Operation { MANUAL_CREATE, MANUAL_CORRECT }
    public enum Decision { NORMAL, CONFIRMATION_REQUIRED, REJECTED }
    public enum Reason { HISTORY_UNKNOWN, OUTSIDE_ENROLLMENT, NON_ACTIVE, USER_NOT_FOUND, FUTURE_DATE }

    /** 判定根拠を保持。確認済みトークンや保存許可ではない。 */
    public record Evaluation(long userId, LocalDate targetDate, Operation operation,
                             Decision decision, Set<Reason> reasons,
                             Optional<UserStatusHistory> history) {
        public Evaluation {
            if (userId <= 0 || targetDate == null || operation == null || decision == null
                    || reasons == null || history == null) {
                throw new IllegalArgumentException("INVALID_ELIGIBILITY_RESULT");
            }
            reasons = Set.copyOf(reasons);
        }
    }

    private final UserHistoryResolver historyResolver = new UserHistoryResolver();
    private final UserEnrollmentPolicy enrollmentPolicy = new UserEnrollmentPolicy();

    /** 対象日の履歴のみを使用。userExists・operationDateは呼出元の信頼できる情報。 */
    public Evaluation evaluateManual(long userId, boolean userExists, LocalDate targetDate,
                                     LocalDate operationDate, Operation operation,
                                     List<UserStatusHistory> histories) {
        if (userId <= 0 || targetDate == null || operationDate == null
                || operation == null || histories == null) {
            throw new IllegalArgumentException("INVALID_ELIGIBILITY_QUERY");
        }
        if (!userExists) {
            return new Evaluation(userId, targetDate, operation, Decision.REJECTED,
                    Set.of(Reason.USER_NOT_FOUND), Optional.empty());
        }
        if (targetDate.isAfter(operationDate)) {
            return new Evaluation(userId, targetDate, operation, Decision.REJECTED,
                    Set.of(Reason.FUTURE_DATE), Optional.empty());
        }
        // Resolver validates malformed lists; do not reinterpret them as missing history.
        Optional<UserStatusHistory> resolved = historyResolver.resolveForDate(userId, targetDate, histories);
        if (resolved.isEmpty()) {
            return new Evaluation(userId, targetDate, operation, Decision.CONFIRMATION_REQUIRED,
                    Set.of(Reason.HISTORY_UNKNOWN), resolved);
        }
        UserStatusHistory history = resolved.orElseThrow();
        EnumSet<Reason> reasons = EnumSet.noneOf(Reason.class);
        if (!enrollmentPolicy.isWithinEnrollmentPeriod(history.enrollmentStartDate(),
                history.enrollmentEndDate(), targetDate)) {
            reasons.add(Reason.OUTSIDE_ENROLLMENT);
        }
        if (history.status() != UserStatus.ACTIVE) {
            reasons.add(Reason.NON_ACTIVE);
        }
        return new Evaluation(userId, targetDate, operation,
                reasons.isEmpty() ? Decision.NORMAL : Decision.CONFIRMATION_REQUIRED, reasons, resolved);
    }
}
