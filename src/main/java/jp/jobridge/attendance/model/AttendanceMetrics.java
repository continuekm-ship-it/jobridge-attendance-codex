package jp.jobridge.attendance.model;

/** 計算結果。欠損と確定値0を区別する。単位は遅刻・早退が分、利用時間が秒。 */
public record AttendanceMetrics(Metric lateMinutes, Metric earlyMinutes, Metric usageSeconds) {
    public enum Status { DETERMINED, UNDETERMINABLE, UNCONFIRMED, NOT_APPLICABLE }
    public record Metric(Status status, Long value, boolean missingSchedule, boolean missingActual) {
        public Metric {
            if (status == null || (status == Status.DETERMINED) != (value != null)
                    || (value != null && value < 0)
                    || ((status == Status.DETERMINED || status == Status.NOT_APPLICABLE)
                        && (missingSchedule || missingActual))
                    || (status == Status.UNDETERMINABLE && !missingSchedule)
                    || (status == Status.UNCONFIRMED && (!missingActual || missingSchedule))) {
                throw new IllegalArgumentException("INVALID_METRIC");
            }
        }
        public static Metric determined(long value) { return new Metric(Status.DETERMINED, value, false, false); }
        public static Metric missing(boolean schedule, boolean actual) {
            if (!schedule && !actual) throw new IllegalArgumentException("NO_MISSING_VALUE");
            return new Metric(schedule ? Status.UNDETERMINABLE : Status.UNCONFIRMED, null, schedule, actual);
        }
        public static Metric notApplicable() { return new Metric(Status.NOT_APPLICABLE, null, false, false); }
    }
    public AttendanceMetrics {
        if (lateMinutes == null || earlyMinutes == null || usageSeconds == null)
            throw new IllegalArgumentException("INVALID_METRICS");
    }
}
