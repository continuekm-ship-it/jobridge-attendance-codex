package jp.jobridge.attendance.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.model.AttendanceState;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;

/** DB非依存の業務判定のみ。入力は最新ロック下の正本を想定。
 * 端末認証、資格、時計の信頼性、予約、保存と再送の判定は含まない。 */
public final class QrPunchPolicy {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final UserEnrollmentPolicy enrollment = new UserEnrollmentPolicy();
    private final AttendanceStateResolver states = new AttendanceStateResolver();
    public enum Decision { CHECK_IN, CHECK_OUT, INELIGIBLE, COOLDOWN, CLOCK_REVERSED,
        ALREADY_FINISHED, REMOTE_OR_ABSENT, DELETED_ONLY, INVALID_SNAPSHOT, INVALID_ACTUAL_TIME }

    /** QR資格の発行可否のみ。新規打刻の許可とは異なる。 */
    public boolean eligibleForIssue(User user, LocalDate operationDate) {
        return user != null && operationDate != null
                && (user.status() == UserStatus.ACTIVE || user.status() == UserStatus.SUSPENDED)
                && (user.enrollmentEndDate() == null || !operationDate.isAfter(user.enrollmentEndDate()));
    }

    public LocalDate targetDate(long operationEpochMs) {
        if (operationEpochMs < 0) throw new IllegalArgumentException("INVALID_OPERATION_TIME");
        LocalDate date = Instant.ofEpochMilli(operationEpochMs).atZone(JST).toLocalDate();
        if (date.getYear() > 9999) throw new IllegalArgumentException("INVALID_OPERATION_DATE");
        return date;
    }

    /** rowsは対象利用者・対象日の有効行と削除済み行の完全な集合。scanは日付に依存しない。
     * nullのscanは未成功の確定情報。UNKNOWNをnullとして扱ってはならない。 */
    public Decision evaluate(User user, long operationEpochMs, Long lastSuccessEpochMs, List<Attendance> rows) {
        if (operationEpochMs < 0 || (lastSuccessEpochMs != null && lastSuccessEpochMs < 0)) return Decision.INVALID_ACTUAL_TIME;
        if (user == null || rows == null) return Decision.INVALID_SNAPSHOT;
        LocalDate date;
        try { date = targetDate(operationEpochMs); }
        catch (IllegalArgumentException ex) { return Decision.INVALID_ACTUAL_TIME; }
        if (!enrollment.isEligibleForQr(user.status(), user.enrollmentStartDate(), user.enrollmentEndDate(), date))
            return Decision.INELIGIBLE;
        Attendance active = null;
        boolean deleted = false;
        var ids = new HashSet<Long>();
        for (Attendance row : rows) {
            if (row == null || row.userId() != user.id() || !row.attendanceDate().equals(date) || !ids.add(row.id()))
                return Decision.INVALID_SNAPSHOT;
            if (row.isDeleted()) deleted = true;
            else { if (active != null) return Decision.INVALID_SNAPSHOT; active = row; }
        }
        if (lastSuccessEpochMs != null) {
            if (operationEpochMs < lastSuccessEpochMs) return Decision.CLOCK_REVERSED;
            if (operationEpochMs - lastSuccessEpochMs < 60_000L) return Decision.COOLDOWN;
        }
        if (active == null) return deleted ? Decision.DELETED_ONLY : Decision.CHECK_IN;
        AttendanceState state = states.resolve(date, date, true, active.attendanceType(),
                active.actualStartAtEpochS(), active.actualEndAtEpochS(), false);
        return switch (state) {
            case ONSITE_IN_PROGRESS -> operationEpochMs / 1000 < active.actualStartAtEpochS()
                    ? Decision.INVALID_ACTUAL_TIME : Decision.CHECK_OUT;
            case ONSITE_FINISHED -> Decision.ALREADY_FINISHED;
            case REMOTE_IN_PROGRESS, REMOTE_FINISHED, ABSENT -> Decision.REMOTE_OR_ABSENT;
            default -> Decision.INVALID_SNAPSHOT;
        };
    }
}
