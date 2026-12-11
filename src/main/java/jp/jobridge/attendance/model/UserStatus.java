package jp.jobridge.attendance.model;

/** 承認済みの利用者状態。遷移・保存処理は別責務。 */
public enum UserStatus {
    ACTIVE, SUSPENDED, GRADUATED, ENDED
}
