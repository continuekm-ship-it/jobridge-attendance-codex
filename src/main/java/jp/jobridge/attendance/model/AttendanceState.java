package jp.jobridge.attendance.model;

/** 表示用の導出状態。DBに保存しない。 */
public enum AttendanceState {
    UNCONFIRMED, ONSITE_IN_PROGRESS, ONSITE_FINISHED, REMOTE_IN_PROGRESS,
    REMOTE_FINISHED, END_MISSING, ABSENT, DELETED
}
