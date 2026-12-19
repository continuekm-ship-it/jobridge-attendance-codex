package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** QR-IMPL12 (slice 3) candidate catalog for manual attendance register/correct/delete/restore, detail, history and day list.
 * Not registered with APPLICATION or Spring. Nullable columns are bound with NULLIF sentinels ('' for text/time, -1 for numbers),
 * so no NULL is ever bound and every statement keeps one fixed shape. Rows are never physically deleted. */
final class AttendanceJdbcSql {
    private AttendanceJdbcSql() {}
    static final String STAFF_READ = UserJdbcSql.STAFF_READ, STAFF_LOCK = UserJdbcSql.STAFF_LOCK;
    static final String USER_READ = UserJdbcSql.USER_READ, USER_LOCK = UserJdbcSql.USER_LOCK;
    static final String LAST_ID = UserJdbcSql.LAST_ID;
    static final String COLUMNS = "id, user_id, attendance_date, attendance_type, scheduled_start_time, scheduled_end_time, schedule_source, "
            + "actual_start_at_epoch_s, actual_end_at_epoch_s, contact_status, start_method, end_method, note, created_by_staff_id, "
            + "updated_by_staff_id, terminal_id, is_deleted, deleted_at_epoch_ms, deleted_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    static final String HISTORIES = "SELECT " + UserJdbcSql.HISTORY_COLUMNS + " FROM user_status_history WHERE user_id = ? ORDER BY effective_from_date, recorded_at_epoch_ms, id";
    static final String HISTORIES_LOCK = HISTORIES + " FOR UPDATE";
    private static final String BASE_COLS = "id, user_id, effective_from_date, start_time, end_time, updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    private static final String DAILY_COLS = "id, user_id, schedule_date, start_time, end_time, updated_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";
    static final String BASES = "SELECT " + BASE_COLS + " FROM user_schedules WHERE user_id = ? ORDER BY effective_from_date, id";
    static final String BASES_LOCK = BASES + " LOCK IN SHARE MODE";
    static final String DAILIES = "SELECT " + DAILY_COLS + " FROM daily_schedules WHERE user_id = ? ORDER BY schedule_date, id";
    static final String DAILIES_LOCK = DAILIES + " LOCK IN SHARE MODE";
    static final String DAY = "SELECT " + COLUMNS + " FROM attendance WHERE user_id = ? AND attendance_date = ? ORDER BY id";
    static final String DAY_LOCK = DAY + " FOR UPDATE";
    static final String BY_ID = "SELECT " + COLUMNS + " FROM attendance WHERE id = ?";
    static final String BY_ID_LOCK = BY_ID + " FOR UPDATE";
    static final String HISTORY_BY_ATTENDANCE = "SELECT id, attendance_id, operation_type, before_data, after_data, staff_id, reason, operated_at_epoch_ms "
            + "FROM attendance_history WHERE attendance_id = ? ORDER BY operated_at_epoch_ms, id";

    static final String INSERT = "INSERT INTO attendance (user_id, attendance_date, attendance_type, scheduled_start_time, scheduled_end_time, schedule_source, "
            + "actual_start_at_epoch_s, actual_end_at_epoch_s, contact_status, start_method, end_method, note, created_by_staff_id, updated_by_staff_id, "
            + "terminal_id, is_deleted, deleted_at_epoch_ms, deleted_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms) VALUES "
            + "(?, ?, ?, NULLIF(?, ''), NULLIF(?, ''), ?, NULLIF(?, -1), NULLIF(?, -1), NULLIF(?, ''), NULLIF(?, ''), NULLIF(?, ''), NULLIF(?, ''), ?, ?, NULL, 0, NULL, NULL, 1, ?, ?)";
    static final String CORRECT = "UPDATE attendance SET attendance_type = ?, scheduled_start_time = NULLIF(?, ''), scheduled_end_time = NULLIF(?, ''), schedule_source = ?, "
            + "actual_start_at_epoch_s = NULLIF(?, -1), actual_end_at_epoch_s = NULLIF(?, -1), contact_status = NULLIF(?, ''), start_method = NULLIF(?, ''), "
            + "end_method = NULLIF(?, ''), note = NULLIF(?, ''), updated_by_staff_id = ?, version = ?, updated_at_epoch_ms = ? "
            + "WHERE id = ? AND user_id = ? AND version = ? AND is_deleted = 0";
    static final String DELETE = "UPDATE attendance SET is_deleted = 1, deleted_at_epoch_ms = ?, deleted_by_staff_id = ?, updated_by_staff_id = ?, version = ?, updated_at_epoch_ms = ? "
            + "WHERE id = ? AND user_id = ? AND version = ? AND is_deleted = 0";
    static final String RESTORE = "UPDATE attendance SET is_deleted = 0, deleted_at_epoch_ms = NULL, deleted_by_staff_id = NULL, updated_by_staff_id = ?, version = ?, updated_at_epoch_ms = ? "
            + "WHERE id = ? AND user_id = ? AND version = ? AND is_deleted = 1";
    static final String HISTORY_INSERT = "INSERT INTO attendance_history (attendance_id, operation_type, before_data, after_data, staff_id, reason, operated_at_epoch_ms) "
            + "VALUES (?, ?, NULLIF(?, ''), ?, ?, NULLIF(?, ''), ?)";

    private static String listWhere(boolean user) { return " WHERE a.attendance_date = ? AND a.is_deleted = ?" + (user ? " AND a.user_id = ?" : ""); }
    static String count(boolean user) { return "SELECT COUNT(*) FROM attendance a" + listWhere(user); }
    static String page(boolean user) {
        return "SELECT " + java.util.Arrays.stream(COLUMNS.split(", ")).map(c -> "a." + c + " AS " + c).collect(java.util.stream.Collectors.joining(", ")) + ", u.name AS u_name, u.name_kana AS u_name_kana, "
                + "u.enrollment_start_date AS u_start, u.enrollment_end_date AS u_end, u.status AS u_status, u.version AS u_version, "
                + "u.created_at_epoch_ms AS u_created, u.updated_at_epoch_ms AS u_updated FROM attendance a JOIN users u ON u.id = a.user_id"
                + listWhere(user) + " ORDER BY a.user_id, a.id LIMIT 20 OFFSET ?";
    }

    private static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES ";
    static final String AUDIT_SUCCESS = AUDIT + "(?, 'STAFF', ?, ?, 'ATTENDANCE', ?, 'SUCCESS', NULL, NULL, ?)";
    static final String AUDIT_SUCCESS_ADDRESS = AUDIT + "(?, 'STAFF', ?, ?, 'ATTENDANCE', ?, 'SUCCESS', NULL, ?, ?)";
    static final Set<String> OPERATIONS = Set.of("ATTENDANCE_CREATE", "ATTENDANCE_CORRECT", "ATTENDANCE_DELETE", "ATTENDANCE_RESTORE");

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), TIME = lng(v -> v >= 0), COUNT = lng(v -> v >= 0 && v < Long.MAX_VALUE / 20 * 20),
            SENTINEL = lng(v -> v >= -1), FLAG = lng(v -> v == 0 || v == 1),
            DATE = txt(s -> s != null && s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")),
            CLOCK = txt(s -> s != null && (s.isEmpty() || s.matches("([01][0-9]|2[0-3]):[0-5][0-9]:00"))),
            TYPE = txt(Set.of("ONSITE", "REMOTE", "ABSENT")::contains), SOURCE = txt(Set.of("BASE", "DAILY", "CORRECTION", "UNSET")::contains),
            CONTACT = txt(s -> s != null && (s.isEmpty() || s.equals("CONTACTED") || s.equals("NOT_CONTACTED"))),
            METHOD = txt(s -> s != null && (s.isEmpty() || s.equals("QR") || s.equals("MANUAL"))),
            TEXT = txt(s -> s != null && s.length() <= 500 && s.codePoints().noneMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)),
            JSON = txt(s -> s != null && !s.isEmpty() && s.length() <= 20000 && s.startsWith("{") && s.endsWith("}")),
            JSON_OR_EMPTY = txt(s -> s != null && s.length() <= 20000 && (s.isEmpty() || s.startsWith("{") && s.endsWith("}"))),
            HISTORY_OP = txt(Set.of("CREATE", "CORRECT", "DELETE", "RESTORE")::contains),
            OP = txt(OPERATIONS::contains), TARGET = txt(s -> s != null && s.matches("[1-9][0-9]{0,18}")),
            DETAILS = txt(s -> s != null && s.matches("[A-Za-z0-9_=,]{1,300}")), ADDRESS = txt(StaffJdbcSql::validAddress);

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_READ, List.of(POS)); m.put(STAFF_LOCK, List.of(POS)); m.put(USER_READ, List.of(POS)); m.put(USER_LOCK, List.of(POS));
        m.put(LAST_ID, List.of());
        for (String s : List.of(HISTORIES, HISTORIES_LOCK, BASES, BASES_LOCK, DAILIES, DAILIES_LOCK, BY_ID, BY_ID_LOCK, HISTORY_BY_ATTENDANCE)) m.put(s, List.of(POS));
        m.put(DAY, List.of(POS, DATE)); m.put(DAY_LOCK, List.of(POS, DATE));
        m.put(INSERT, List.of(POS, DATE, TYPE, CLOCK, CLOCK, SOURCE, SENTINEL, SENTINEL, CONTACT, METHOD, METHOD, TEXT, POS, POS, TIME, TIME));
        m.put(CORRECT, List.of(TYPE, CLOCK, CLOCK, SOURCE, SENTINEL, SENTINEL, CONTACT, METHOD, METHOD, TEXT, POS, POS, TIME, POS, POS, POS));
        m.put(DELETE, List.of(TIME, POS, POS, POS, TIME, POS, POS, POS));
        m.put(RESTORE, List.of(POS, POS, TIME, POS, POS, POS));
        m.put(HISTORY_INSERT, List.of(POS, HISTORY_OP, JSON_OR_EMPTY, JSON, POS, TEXT, TIME));
        for (boolean user : new boolean[]{false, true}) {
            var c = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>(List.of(DATE, FLAG)); if (user) c.add(POS);
            m.put(count(user), List.copyOf(c));
            var p = new java.util.ArrayList<>(c); p.add(COUNT);
            m.put(page(user), List.copyOf(p));
        }
        m.put(AUDIT_SUCCESS, List.of(TIME, POS, OP, TARGET, DETAILS));
        m.put(AUDIT_SUCCESS_ADDRESS, List.of(TIME, POS, OP, TARGET, ADDRESS, DETAILS));
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
