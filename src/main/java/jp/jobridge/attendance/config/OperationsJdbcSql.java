package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** QR-IMPL14 (slice 6a/6b) candidate catalog: the one settings key, the operation-log list and the backup-history list.
 * Not registered with APPLICATION or Spring. The list statements never select free text (details, source address) or backup
 * file names / hashes. The only writes are one settings UPDATE and one success audit INSERT. */
final class OperationsJdbcSql {
    private OperationsJdbcSql() {}
    static final String KEY = "NOTIFICATION_SOUND";
    static final String STAFF_READ = UserJdbcSql.STAFF_READ, STAFF_LOCK = UserJdbcSql.STAFF_LOCK;
    static final String SETTING_READ = "SELECT `value`, version FROM settings WHERE `key` = ?";
    static final String SETTING_LOCK = SETTING_READ + " FOR UPDATE";
    static final String SETTING_UPDATE = "UPDATE settings SET `value` = ?, updated_by_staff_id = ?, version = ?, updated_at_epoch_ms = ? WHERE `key` = ? AND version = ?";
    static final String AUDIT_SETTINGS = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) "
            + "VALUES (?, 'STAFF', ?, 'SETTINGS_CHANGE', 'SETTINGS', NULL, 'SUCCESS', NULL, NULL, ?)";
    private static final String AUDIT_COLS = "SELECT id, operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result FROM operation_logs "
            + "WHERE operated_at_epoch_ms >= ? AND operated_at_epoch_ms < ? "
            + "AND ((actor_type = 'SYSTEM' AND actor_id IS NULL) OR (actor_type IN ('STAFF', 'TERMINAL') AND actor_id > 0))";
    static final String AUDIT_ALL = AUDIT_COLS + " ORDER BY operated_at_epoch_ms DESC, id DESC";
    static final String AUDIT_BY_RESULT = AUDIT_COLS + " AND result = ? ORDER BY operated_at_epoch_ms DESC, id DESC";
    static final String BACKUP_LIST = "SELECT id, execution_type, executed_by_staff_id, started_at_epoch_ms, finished_at_epoch_ms, result "
            + "FROM backup_history ORDER BY started_at_epoch_ms DESC, id DESC LIMIT 101";

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), TIME = lng(v -> v >= 0),
            VERSION = lng(v -> v > 0 && v < Long.MAX_VALUE),
            KEY_RULE = txt(KEY::equals), BOOL = txt(s -> "true".equals(s) || "false".equals(s)),
            RESULT = txt(s -> "SUCCESS".equals(s) || "FAILURE".equals(s)),
            DETAILS = txt(s -> s != null && s.matches("[A-Za-z0-9_=,]{1,300}"));

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_READ, List.of(POS)); m.put(STAFF_LOCK, List.of(POS));
        m.put(SETTING_READ, List.of(KEY_RULE)); m.put(SETTING_LOCK, List.of(KEY_RULE));
        m.put(SETTING_UPDATE, List.of(BOOL, POS, VERSION, TIME, KEY_RULE, VERSION));
        m.put(AUDIT_SETTINGS, List.of(TIME, POS, DETAILS));
        m.put(AUDIT_ALL, List.of(TIME, TIME));
        m.put(AUDIT_BY_RESULT, List.of(TIME, TIME, RESULT));
        m.put(BACKUP_LIST, List.of());
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
