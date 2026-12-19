package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** QR-IMPL04 candidate catalog: administrator reconciliation evidence and the initial guard row.
 * Not registered with APPLICATION or Spring. Third catalog beside QrJdbcSql and QrPunchSql. */
final class QrAdminSql {
    private QrAdminSql() {}

    /** Same derivation as QrGuardPolicy.requestHash: SHA-256 of "JOBRIDGE:QR:GUARD-REQUEST:V1" 0x00 requestId, lowercase hex.
     * Must be confirmed against the real MariaDB at stage 3 (SHA2/CHAR(0) behaviour). */
    static final String PENDING_RESULT = "SELECT request_id, result_code, result_type, user_id, attendance_id, actual_at_epoch_s, "
            + "processed_at_epoch_ms FROM qr_requests WHERE terminal_id = ? "
            + "AND SHA2(CONCAT('JOBRIDGE:QR:GUARD-REQUEST:V1', CHAR(0), request_id), 256) = ? LOCK IN SHARE MODE";
    static final String STAFF_LOCK = "SELECT id, role, is_active, auth_version FROM staff WHERE id = ? FOR UPDATE";
    static final String ATTENDANCE_SINCE = "SELECT id FROM attendance WHERE terminal_id = ? AND updated_at_epoch_ms >= ? LOCK IN SHARE MODE";
    static final String SCAN_SINCE = "SELECT user_id FROM qr_scan_state WHERE last_success_at_epoch_ms >= ? LOCK IN SHARE MODE";
    static final String ATTENDANCE_BY_ID = "SELECT id, user_id, terminal_id, actual_start_at_epoch_s, actual_end_at_epoch_s "
            + "FROM attendance WHERE id = ? LOCK IN SHARE MODE";
    static final String SCAN_BY_USER = "SELECT last_success_at_epoch_ms FROM qr_scan_state WHERE user_id = ? LOCK IN SHARE MODE";
    static final String AUDIT_AT = "SELECT id FROM operation_logs WHERE operation_type = ? AND target_type = 'TERMINAL' "
            + "AND target_id = ? AND operated_at_epoch_ms = ?";
    static final String GUARD_INSERT_INITIAL = "INSERT INTO qr_terminal_guard (terminal_id, guard_state, pending_request_hash, "
            + "pending_fingerprint, pending_since_epoch_ms, stop_reason, updated_at_epoch_ms, version) "
            + "VALUES (?, 'BLOCKED', NULL, NULL, NULL, 'INITIAL', ?, 1)";
    private static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, "
            + "operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES ";
    static final String AUDIT_INITIALIZED = AUDIT + "(?, 'SYSTEM', NULL, 'QR_GUARD_INITIALIZED', 'TERMINAL', ?, 'SUCCESS', NULL, NULL, NULL)";
    static final String AUDIT_RECONCILED = AUDIT + "(?, 'STAFF', ?, 'QR_GUARD_ADMIN_RECONCILED', 'TERMINAL', ?, 'SUCCESS', ?, NULL, NULL)";

    static final Set<String> AUDIT_OPERATIONS = Set.of("QR_GUARD_INITIALIZED", "QR_GUARD_RESERVED", "QR_GUARD_PROCESSING", "QR_GUARD_RESULT_READY");

    private static ApprovedJdbcOperations.Parameter longRule(Predicate<Long> p) {
        return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v));
    }
    private static ApprovedJdbcOperations.Parameter textRule(Predicate<String> p) {
        return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v));
    }
    private static final ApprovedJdbcOperations.Parameter POSITIVE = longRule(v -> v > 0);
    private static final ApprovedJdbcOperations.Parameter TIME = longRule(v -> v >= 0);
    private static final ApprovedJdbcOperations.Parameter HASH = textRule(v -> v.matches("[0-9a-f]{64}"));
    private static final ApprovedJdbcOperations.Parameter TARGET = textRule(v -> v.matches("[1-9][0-9]{0,18}"));
    private static final ApprovedJdbcOperations.Parameter OPERATION = textRule(AUDIT_OPERATIONS::contains);
    /** Closed reason-code vocabulary supplied by the trusted administrator layer (never free text). */
    static boolean validReasonCode(String v) { return v != null && v.matches("[A-Z][A-Z0-9_]{0,63}"); }
    private static final ApprovedJdbcOperations.Parameter REASON = textRule(QrAdminSql::validReasonCode);

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var rules = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        rules.put(PENDING_RESULT, List.of(POSITIVE, HASH));
        rules.put(STAFF_LOCK, List.of(POSITIVE));
        rules.put(ATTENDANCE_SINCE, List.of(POSITIVE, TIME));
        rules.put(SCAN_SINCE, List.of(TIME));
        rules.put(ATTENDANCE_BY_ID, List.of(POSITIVE));
        rules.put(SCAN_BY_USER, List.of(POSITIVE));
        rules.put(AUDIT_AT, List.of(OPERATION, TARGET, TIME));
        rules.put(GUARD_INSERT_INITIAL, List.of(POSITIVE, TIME));
        rules.put(AUDIT_INITIALIZED, List.of(TIME, TARGET));
        rules.put(AUDIT_RECONCILED, List.of(TIME, POSITIVE, TARGET, REASON));
        return Map.copyOf(rules);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
