package jp.jobridge.attendance.config;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import jp.jobridge.attendance.service.QrRequestIdService;

/** QR-IMPL02 stage 2 candidate catalog (QR punch business SQL). Not registered with APPLICATION or Spring.
 * Complements QrJdbcSql (guard). Both catalogs must be merged only at stage 3 with separate approval. */
final class QrPunchSql {
    private QrPunchSql() {}

    private static final String ATTENDANCE_COLUMNS = "id, user_id, attendance_date, attendance_type, scheduled_start_time, "
            + "scheduled_end_time, schedule_source, actual_start_at_epoch_s, actual_end_at_epoch_s, contact_status, "
            + "start_method, end_method, note, created_by_staff_id, updated_by_staff_id, terminal_id, is_deleted, "
            + "deleted_at_epoch_ms, deleted_by_staff_id, version, created_at_epoch_ms, updated_at_epoch_ms";

    // Lock order: terminal -> guard (QrJdbcSql) -> existing request -> user -> credential/scan -> schedule/attendance -> new request.
    static final String REQUEST_LOCK = "SELECT request_id FROM qr_requests WHERE request_id = ? FOR UPDATE";
    static final String CREDENTIAL_BY_HASH = "SELECT id, user_id FROM qr_credentials WHERE token_hash = ?";
    static final String USER_LOCK = "SELECT id, name, name_kana, enrollment_start_date, enrollment_end_date, status, version, "
            + "created_at_epoch_ms, updated_at_epoch_ms FROM users WHERE id = ? FOR UPDATE";
    static final String CREDENTIAL_LOCK = "SELECT id, user_id, token_hash, revoked_at_epoch_ms FROM qr_credentials WHERE id = ? FOR UPDATE";
    static final String SCAN_LOCK = "SELECT user_id, last_success_at_epoch_ms FROM qr_scan_state WHERE user_id = ? FOR UPDATE";
    static final String BASE_READ = "SELECT id, user_id, effective_from_date, start_time, end_time, updated_by_staff_id, version, "
            + "created_at_epoch_ms, updated_at_epoch_ms FROM user_schedules WHERE user_id = ? AND effective_from_date <= ? "
            + "ORDER BY effective_from_date DESC LIMIT 1 LOCK IN SHARE MODE";
    static final String DAILY_READ = "SELECT id, user_id, schedule_date, start_time, end_time, updated_by_staff_id, version, "
            + "created_at_epoch_ms, updated_at_epoch_ms FROM daily_schedules WHERE user_id = ? AND schedule_date = ? LOCK IN SHARE MODE";
    static final String ATTENDANCE_LOCK = "SELECT " + ATTENDANCE_COLUMNS
            + " FROM attendance WHERE user_id = ? AND attendance_date = ? ORDER BY id FOR UPDATE";
    static final String ATTENDANCE_CHECKOUT = "UPDATE attendance SET actual_end_at_epoch_s = ?, end_method = 'QR', "
            + "updated_by_staff_id = NULL, terminal_id = ?, version = version + 1, updated_at_epoch_ms = ? "
            + "WHERE id = ? AND user_id = ? AND version = ? AND updated_at_epoch_ms = ? AND is_deleted = 0 AND actual_end_at_epoch_s IS NULL";
    static final String SCAN_INSERT = "INSERT INTO qr_scan_state (user_id, last_success_at_epoch_ms) VALUES (?, ?)";
    static final String SCAN_UPDATE = "UPDATE qr_scan_state SET last_success_at_epoch_ms = ? WHERE user_id = ? AND last_success_at_epoch_ms = ?";
    private static final String REQUEST_COLUMNS = "INSERT INTO qr_requests (request_id, terminal_id, request_fingerprint, user_id, "
            + "attendance_id, result_code, result_type, actual_at_epoch_s, processed_at_epoch_ms, result_snapshot) VALUES ";
    static final String REQUEST_INSERT_SUCCESS = REQUEST_COLUMNS + "(?, ?, ?, ?, ?, 'SUCCESS', ?, ?, ?, JSON_OBJECT('displayName', ?))";
    static final String REQUEST_INSERT_INVALID = REQUEST_COLUMNS + "(?, ?, ?, NULL, NULL, 'INVALID_QR', NULL, NULL, ?, NULL)";
    static final String REQUEST_INSERT_REJECT = REQUEST_COLUMNS + "(?, ?, ?, ?, NULL, ?, NULL, NULL, ?, NULL)";
    static final String REQUEST_READ = "SELECT request_id, terminal_id, request_fingerprint, user_id, attendance_id, result_code, "
            + "result_type, actual_at_epoch_s, processed_at_epoch_ms, JSON_VALUE(result_snapshot, '$.displayName') AS display_name "
            + "FROM qr_requests WHERE request_id = ? LOCK IN SHARE MODE";

    /** Scheduled times are bound as 'HH:mm:00' text or written as SQL NULL; shape chosen by the caller. */
    static String attendanceInsert(boolean start, boolean end) {
        return "INSERT INTO attendance (user_id, attendance_date, attendance_type, scheduled_start_time, scheduled_end_time, "
                + "schedule_source, actual_start_at_epoch_s, actual_end_at_epoch_s, contact_status, start_method, end_method, note, "
                + "created_by_staff_id, updated_by_staff_id, terminal_id, is_deleted, deleted_at_epoch_ms, deleted_by_staff_id, "
                + "version, created_at_epoch_ms, updated_at_epoch_ms) VALUES (?, ?, 'ONSITE', " + (start ? "?" : "NULL") + ", "
                + (end ? "?" : "NULL") + ", ?, ?, NULL, NULL, 'QR', NULL, NULL, NULL, NULL, ?, 0, NULL, NULL, 1, ?, ?)";
    }

    private static ApprovedJdbcOperations.Parameter longRule(Predicate<Long> p) {
        return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v));
    }
    private static ApprovedJdbcOperations.Parameter textRule(Predicate<String> p) {
        return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v));
    }
    private static boolean date(String v) {
        try { return LocalDate.parse(v).toString().equals(v); } catch (RuntimeException e) { return false; }
    }
    private static boolean time(String v) {
        try { LocalTime.parse(v); return v.matches("\\d{2}:\\d{2}:00"); }
        catch (RuntimeException e) { return false; }
    }
    private static final ApprovedJdbcOperations.Parameter POSITIVE = longRule(v -> v > 0);
    private static final ApprovedJdbcOperations.Parameter TIME = longRule(v -> v >= 0);
    private static final ApprovedJdbcOperations.Parameter HASH = textRule(v -> v.matches("[0-9a-f]{64}"));
    private static final ApprovedJdbcOperations.Parameter REQUEST_ID = textRule(v -> new QrRequestIdService().validateFormat(v));
    private static final ApprovedJdbcOperations.Parameter DATE = textRule(QrPunchSql::date);
    private static final ApprovedJdbcOperations.Parameter CLOCK = textRule(QrPunchSql::time);
    private static final ApprovedJdbcOperations.Parameter SOURCE = textRule(Set.of("BASE", "DAILY", "UNSET")::contains);
    private static final ApprovedJdbcOperations.Parameter TYPE = textRule(Set.of("CHECK_IN", "CHECK_OUT")::contains);
    private static final ApprovedJdbcOperations.Parameter REJECT = textRule(Set.of("INELIGIBLE", "COOLDOWN", "ALREADY_FINISHED",
            "REMOTE_OR_ABSENT", "DELETED_ONLY", "INVALID_ACTUAL_TIME")::contains);
    private static final ApprovedJdbcOperations.Parameter NAME = textRule(v -> !v.isBlank() && v.codePointCount(0, v.length()) <= 100);

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var rules = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        rules.put(REQUEST_LOCK, List.of(REQUEST_ID));
        rules.put(CREDENTIAL_BY_HASH, List.of(HASH));
        rules.put(USER_LOCK, List.of(POSITIVE));
        rules.put(CREDENTIAL_LOCK, List.of(POSITIVE));
        rules.put(SCAN_LOCK, List.of(POSITIVE));
        rules.put(BASE_READ, List.of(POSITIVE, DATE));
        rules.put(DAILY_READ, List.of(POSITIVE, DATE));
        rules.put(ATTENDANCE_LOCK, List.of(POSITIVE, DATE));
        rules.put(ATTENDANCE_CHECKOUT, List.of(TIME, POSITIVE, TIME, POSITIVE, POSITIVE, POSITIVE, TIME));
        rules.put(SCAN_INSERT, List.of(POSITIVE, TIME));
        rules.put(SCAN_UPDATE, List.of(TIME, POSITIVE, TIME));
        rules.put(REQUEST_INSERT_SUCCESS, List.of(REQUEST_ID, POSITIVE, HASH, POSITIVE, POSITIVE, TYPE, TIME, TIME, NAME));
        rules.put(REQUEST_INSERT_INVALID, List.of(REQUEST_ID, POSITIVE, HASH, TIME));
        rules.put(REQUEST_INSERT_REJECT, List.of(REQUEST_ID, POSITIVE, HASH, POSITIVE, REJECT, TIME));
        rules.put(REQUEST_READ, List.of(REQUEST_ID));
        for (boolean s : new boolean[] {false, true})
            for (boolean e : new boolean[] {false, true}) {
                var p = new java.util.ArrayList<ApprovedJdbcOperations.Parameter>(List.of(POSITIVE, DATE));
                if (s) p.add(CLOCK);
                if (e) p.add(CLOCK);
                p.addAll(List.of(SOURCE, TIME, POSITIVE, TIME, TIME));
                rules.put(attendanceInsert(s, e), List.copyOf(p));
            }
        return Map.copyOf(rules);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
