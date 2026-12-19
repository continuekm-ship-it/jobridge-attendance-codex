package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** QR-IMPL11 (slice 2b) candidate catalog for base/daily schedule read and change. Not registered with APPLICATION or Spring.
 * Attendance is read-only here (identity/version only). Nullable times use separate statement variants (no NULL bound). */
final class ScheduleJdbcSql {
    private ScheduleJdbcSql() {}
    static final String STAFF_READ = UserJdbcSql.STAFF_READ, STAFF_LOCK = UserJdbcSql.STAFF_LOCK;
    static final String USER_READ = UserJdbcSql.USER_READ, USER_LOCK = UserJdbcSql.USER_LOCK;
    static final String HISTORY_LATEST = UserJdbcSql.HISTORY_LATEST, HISTORY_LATEST_LOCK = UserJdbcSql.HISTORY_LATEST_LOCK;
    private static final String BASE_COLS = "id, user_id, effective_from_date, start_time, end_time, updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    private static final String DAILY_COLS = "id, user_id, schedule_date, start_time, end_time, updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    private static final String ATT_COLS = "id, user_id, attendance_date, version, is_deleted, updated_at_epoch_ms";
    static final String BASES = "SELECT " + BASE_COLS + " FROM user_schedules WHERE user_id = ? ORDER BY effective_from_date, id";
    static final String BASES_LOCK = BASES + " FOR UPDATE";
    static final String DAILIES = "SELECT " + DAILY_COLS + " FROM daily_schedules WHERE user_id = ? ORDER BY schedule_date, id";
    static final String DAILIES_LOCK = DAILIES + " FOR UPDATE";
    static final String ATTENDANCE = "SELECT " + ATT_COLS + " FROM attendance WHERE user_id = ? ORDER BY attendance_date, id";
    static final String ATTENDANCE_LOCK = ATTENDANCE + " LOCK IN SHARE MODE";
    static final String LAST_ID = UserJdbcSql.LAST_ID;

    private static String table(boolean base) { return base ? "user_schedules" : "daily_schedules"; }
    private static String dateCol(boolean base) { return base ? "effective_from_date" : "schedule_date"; }
    static String insert(boolean base, boolean start, boolean end) {
        return "INSERT INTO " + table(base) + " (user_id, " + dateCol(base) + ", " + (start ? "start_time, " : "") + (end ? "end_time, " : "")
                + "updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms) VALUES (?, ?, " + (start ? "?, " : "") + (end ? "?, " : "") + "?, 1, ?, ?)";
    }
    static String update(boolean base, boolean start, boolean end) {
        return "UPDATE " + table(base) + " SET start_time = " + (start ? "?" : "NULL") + ", end_time = " + (end ? "?" : "NULL")
                + ", updated_by_staff_id = ?, version = ?, updated_at_epoch_ms = ? WHERE id = ? AND user_id = ? AND version = ?";
    }

    private static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES ";
    static final String AUDIT_SUCCESS = AUDIT + "(?, 'STAFF', ?, ?, 'SCHEDULE', ?, 'SUCCESS', NULL, NULL, ?)";
    static final String AUDIT_SUCCESS_ADDRESS = AUDIT + "(?, 'STAFF', ?, ?, 'SCHEDULE', ?, 'SUCCESS', NULL, ?, ?)";
    static final Set<String> OPERATIONS = Set.of("SCHEDULE_CREATE", "SCHEDULE_UPDATE", "SCHEDULE_UNCHANGED");

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), TIME = lng(v -> v >= 0),
            DATE = txt(s -> s != null && s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")),
            CLOCK = txt(s -> s != null && s.matches("([01][0-9]|2[0-3]):[0-5][0-9]:00")),
            OP = txt(OPERATIONS::contains), TARGET = txt(s -> s != null && s.matches("[1-9][0-9]{0,18}")),
            DETAILS = txt(s -> s != null && s.matches("[A-Za-z0-9=:/ .-]{1,300}")), ADDRESS = txt(StaffJdbcSql::validAddress);

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_READ, List.of(POS)); m.put(STAFF_LOCK, List.of(POS));
        m.put(USER_READ, List.of(POS)); m.put(USER_LOCK, List.of(POS));
        m.put(HISTORY_LATEST, List.of(POS)); m.put(HISTORY_LATEST_LOCK, List.of(POS));
        for (String s : List.of(BASES, BASES_LOCK, DAILIES, DAILIES_LOCK, ATTENDANCE, ATTENDANCE_LOCK)) m.put(s, List.of(POS));
        m.put(LAST_ID, List.of());
        for (boolean base : new boolean[]{true, false}) for (boolean start : new boolean[]{false, true}) for (boolean end : new boolean[]{false, true}) {
            var ins = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            ins.add(POS); ins.add(DATE); if (start) ins.add(CLOCK); if (end) ins.add(CLOCK); ins.add(POS); ins.add(TIME); ins.add(TIME);
            m.put(insert(base, start, end), List.copyOf(ins));
            var upd = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>();
            if (start) upd.add(CLOCK); if (end) upd.add(CLOCK); upd.add(POS); upd.add(POS); upd.add(TIME); upd.add(POS); upd.add(POS); upd.add(POS);
            m.put(update(base, start, end), List.copyOf(upd));
        }
        m.put(AUDIT_SUCCESS, List.of(TIME, POS, OP, TARGET, DETAILS));
        m.put(AUDIT_SUCCESS_ADDRESS, List.of(TIME, POS, OP, TARGET, ADDRESS, DETAILS));
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
