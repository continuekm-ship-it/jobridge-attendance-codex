package jp.jobridge.attendance.service;

import java.time.LocalDate;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.AttendanceState;
import static jp.jobridge.attendance.model.AttendanceState.*;

/** 勤怠状態のみ。対象者選定・未来/期間外/履歴不明の別属性は呼出元の責務。 */
public final class AttendanceStateResolver {
    public AttendanceState resolve(LocalDate date, LocalDate referenceDate, boolean targetConfirmed,
                                   AttendanceType type, Long start, Long end, boolean deleted) {
        AttendanceCalculator.requireDate(date); AttendanceCalculator.requireDate(referenceDate);
        if(date.isAfter(referenceDate)) throw new IllegalArgumentException("FUTURE_DATE_OUTSIDE_STATE_SCOPE");
        if(type==null) {
            if(!targetConfirmed || start!=null || end!=null || deleted)
                throw new IllegalArgumentException("INVALID_MISSING_ATTENDANCE");
            return UNCONFIRMED;
        }
        AttendanceCalculator.validateActualShape(type,date,start,end);
        if(deleted) return DELETED;
        if(type==AttendanceType.ABSENT) return ABSENT;
        if(end==null && date.isBefore(referenceDate)) return END_MISSING;
        return type==AttendanceType.ONSITE ? (end==null ? ONSITE_IN_PROGRESS : ONSITE_FINISHED)
                : (end==null ? REMOTE_IN_PROGRESS : REMOTE_FINISHED);
    }
}
