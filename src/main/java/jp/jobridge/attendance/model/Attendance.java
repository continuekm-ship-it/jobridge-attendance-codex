package jp.jobridge.attendance.model;

import java.time.*;
import jp.jobridge.attendance.service.AttendanceCalculator;
import jp.jobridge.attendance.service.AttendanceInputPolicy;

/** Immutable persisted attendance. No generated active_slot field. */
public record Attendance(long id, long userId, LocalDate attendanceDate, AttendanceType attendanceType,
        LocalTime scheduledStartTime, LocalTime scheduledEndTime, Source scheduleSource,
        Long actualStartAtEpochS, Long actualEndAtEpochS, String contactStatus,
        RegistrationMethod startMethod, RegistrationMethod endMethod, String note,
        Long createdByStaffId, Long updatedByStaffId, Long terminalId, boolean isDeleted,
        Long deletedAtEpochMs, Long deletedByStaffId, long version, long createdAtEpochMs, long updatedAtEpochMs) {
    public enum Source {
        BASE("基本予定"), DAILY("日別予定"), CORRECTION("編集"), UNSET("未設定");
        private final String label;
        Source(String label){this.label=label;}
        /** Display text only. */
        public String label(){return label;}
    }
    public Attendance {
        if (id <= 0 || userId <= 0 || version <= 0 || scheduleSource == null
                || updatedAtEpochMs < createdAtEpochMs || !positive(createdByStaffId)
                || !positive(updatedByStaffId) || !positive(terminalId) || !positive(deletedByStaffId)
                || (isDeleted ? deletedAtEpochMs == null || deletedByStaffId == null : deletedAtEpochMs != null || deletedByStaffId != null)
                || (deletedAtEpochMs != null && (deletedAtEpochMs < createdAtEpochMs || deletedAtEpochMs > updatedAtEpochMs))
                || (scheduleSource == Source.UNSET && (scheduledStartTime != null || scheduledEndTime != null)))
            throw new IllegalArgumentException("INVALID_ATTENDANCE_ROW");
        var input = new AttendanceInputPolicy();
        new AttendanceCalculator().calculate(attendanceType, attendanceDate, scheduledStartTime, scheduledEndTime,
                actualStartAtEpochS, actualEndAtEpochS);
        // Row shape, not a new operation-time restriction on historical data.
        input.validateContact(attendanceType, contactStatus);
        input.validateText(note);
        if ((actualStartAtEpochS == null) != (startMethod == null) || (actualEndAtEpochS == null) != (endMethod == null)
                || (attendanceType == AttendanceType.REMOTE && (startMethod != RegistrationMethod.MANUAL
                    || (endMethod != null && endMethod != RegistrationMethod.MANUAL))))
            throw new IllegalArgumentException("INVALID_METHOD");
    }
    private static boolean positive(Long id) { return id == null || id > 0; }
    @Override public String toString() { return "Attendance[REDACTED]"; }
}
