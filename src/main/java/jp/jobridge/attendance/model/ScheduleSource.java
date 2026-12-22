package jp.jobridge.attendance.model;

/** 予定解決専用。CORRECTIONは勤怠訂正側の責務。 */
public enum ScheduleSource {
    BASE("基本予定"), DAILY("日別予定"), UNSET("未設定");
    private final String label;
    ScheduleSource(String label){this.label=label;}
    /** Display text only. */
    public String label(){return label;}
}
