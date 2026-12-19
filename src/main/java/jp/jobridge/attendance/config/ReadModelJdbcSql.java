package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** QR-IMPL13 (slices 4+5) candidate catalog for the read-only attendance search/dashboard and period report.
 * SELECT only. Not registered with APPLICATION or Spring. One fixed set of bulk statements (no per-user SQL), explicit columns,
 * each in two variants: all users, or the single requested user. */
final class ReadModelJdbcSql {
    private ReadModelJdbcSql() {}
    static final String STAFF_READ = UserJdbcSql.STAFF_READ;
    private static final String USER_COLS = UserJdbcSql.COLUMNS;
    private static final String HISTORY_COLS = UserJdbcSql.HISTORY_COLUMNS;
    private static final String BASE_COLS = "id, user_id, effective_from_date, start_time, end_time, updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    private static final String DAILY_COLS = "id, user_id, schedule_date, start_time, end_time, updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    private static final String SAME_AS_ATTENDANCE = AttendanceJdbcSql.COLUMNS;

    static String users(boolean byUser) { return "SELECT " + USER_COLS + " FROM users" + (byUser ? " WHERE id = ?" : "") + " ORDER BY id"; }
    static String histories(boolean byUser) { return "SELECT " + HISTORY_COLS + " FROM user_status_history" + (byUser ? " WHERE user_id = ?" : "") + " ORDER BY user_id, effective_from_date, recorded_at_epoch_ms, id"; }
    static String bases(boolean byUser) { return "SELECT " + BASE_COLS + " FROM user_schedules" + (byUser ? " WHERE user_id = ?" : "") + " ORDER BY user_id, effective_from_date, id"; }
    static String dailies(boolean byUser) { return "SELECT " + DAILY_COLS + " FROM daily_schedules" + (byUser ? " WHERE user_id = ?" : "") + " ORDER BY user_id, schedule_date, id"; }
    /** Active and deleted rows in the inclusive range. */
    static String range(boolean byUser) { return "SELECT " + SAME_AS_ATTENDANCE + " FROM attendance WHERE attendance_date BETWEEN ? AND ?" + (byUser ? " AND user_id = ?" : "") + " ORDER BY user_id, attendance_date, id"; }
    private static final String INCOMPLETE_WHERE = " FROM attendance WHERE is_deleted = 0 AND attendance_date < ? AND attendance_type IN ('ONSITE', 'REMOTE') "
            + "AND actual_start_at_epoch_s IS NOT NULL AND actual_end_at_epoch_s IS NULL";
    static String incomplete(boolean byUser) { return "SELECT user_id, attendance_date" + INCOMPLETE_WHERE + (byUser ? " AND user_id = ?" : "") + " ORDER BY user_id, attendance_date"; }
    static String incompleteCount(boolean byUser) { return "SELECT COUNT(*)" + INCOMPLETE_WHERE + (byUser ? " AND user_id = ?" : ""); }

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), DATE = txt(s -> s != null && s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"));

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_READ, List.of(POS));
        for (boolean byUser : new boolean[]{false, true}) {
            List<ApprovedJdbcOperations.Parameter> one = byUser ? List.of(POS) : List.of();
            m.put(users(byUser), one); m.put(histories(byUser), one); m.put(bases(byUser), one); m.put(dailies(byUser), one);
            m.put(range(byUser), byUser ? List.of(DATE, DATE, POS) : List.of(DATE, DATE));
            m.put(incomplete(byUser), byUser ? List.of(DATE, POS) : List.of(DATE));
            m.put(incompleteCount(byUser), byUser ? List.of(DATE, POS) : List.of(DATE));
        }
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
