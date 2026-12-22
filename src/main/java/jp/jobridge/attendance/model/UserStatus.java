package jp.jobridge.attendance.model;

/** 承認済みの利用者状態。遷移・保存処理は別責務。 */
public enum UserStatus {
    ACTIVE("在籍中"), SUSPENDED("休止中"), GRADUATED("卒業／就職"), ENDED("その他利用終了");
    private final String label;
    UserStatus(String label){this.label=label;}
    /** Display text only. */
    public String label(){return label;}
}
