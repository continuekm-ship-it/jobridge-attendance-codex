package jp.jobridge.attendance.config;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import jp.jobridge.attendance.security.PasswordHashService;

/** IMP-02C candidate catalog. Not registered with APPLICATION or Spring. */
final class StaffJdbcSql {
    private StaffJdbcSql() {}

    static final String ACCOUNT_COLUMNS = "id, login_id, name, password_hash, role, is_active, "
            + "must_change_password, failed_login_count, locked_until_epoch_ms, auth_version, version, "
            + "created_at_epoch_ms, updated_at_epoch_ms";
    static final String BY_ID = "SELECT " + ACCOUNT_COLUMNS + " FROM staff WHERE id = ?";
    static final String BY_LOGIN = "SELECT " + ACCOUNT_COLUMNS + " FROM staff WHERE login_id = ?";
    static final String LOCK_BY_ID = BY_ID + " FOR UPDATE";
    static final String SUMMARIES = "SELECT id, login_id, name, role, is_active, version FROM staff ORDER BY id";
    private static final String WHERE = " WHERE id = ? AND version = ? AND auth_version = ? AND is_active = 1";
    static final String CLEAR_FAILURES = "UPDATE staff SET failed_login_count = 0, locked_until_epoch_ms = NULL, "
            + "version = version + 1, updated_at_epoch_ms = ?" + WHERE;
    static final String FAILURE = "UPDATE staff SET failed_login_count = ?, locked_until_epoch_ms = NULL, "
            + "version = version + 1, updated_at_epoch_ms = ?" + WHERE;
    static final String LOCK = "UPDATE staff SET failed_login_count = 5, locked_until_epoch_ms = ?, "
            + "version = version + 1, updated_at_epoch_ms = ?" + WHERE;
    static final String PASSWORD = "UPDATE staff SET password_hash = ?, must_change_password = 0, "
            + "failed_login_count = 0, locked_until_epoch_ms = NULL, version = version + 1, "
            + "auth_version = auth_version + 1, updated_at_epoch_ms = ?" + WHERE;

    // Fixed audit vocabulary. Unknown login never stores the submitted identifier.
    private static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, "
            + "operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES ";
    static final String AUDIT_SUCCESS = AUDIT + "(?, 'STAFF', ?, ?, 'STAFF', ?, 'SUCCESS', NULL, NULL, NULL)";
    static final String AUDIT_DENIAL = AUDIT + "(?, 'SYSTEM', NULL, ?, 'STAFF', ?, 'FAILURE', ?, NULL, NULL)";
    static final String AUDIT_PASSWORD_MISMATCH = AUDIT + "(?, 'STAFF', ?, 'PASSWORD_CHANGE', 'STAFF', ?, 'FAILURE', 'INVALID_PASSWORD', NULL, NULL)";
    static final String AUDIT_UNKNOWN = AUDIT + "(?, 'SYSTEM', NULL, 'LOGIN', NULL, NULL, 'FAILURE', 'UNKNOWN_LOGIN', NULL, NULL)";
    static final String AUDIT_ADMISSION_RATE = AUDIT + "(?, 'SYSTEM', NULL, 'AUTH_ADMISSION_REJECTED', NULL, NULL, 'FAILURE', 'RATE_LIMIT', NULL, ?)";
    static final String AUDIT_ADMISSION_BUSY = AUDIT + "(?, 'SYSTEM', NULL, 'AUTH_ADMISSION_REJECTED', NULL, NULL, 'FAILURE', 'BUSY', NULL, ?)";
    private static final Set<String> OPERATIONS = Set.of("LOGIN", "PASSWORD_CHANGE");
    private static final Set<String> REASONS = Set.of("INACTIVE", "LOCKED", "INVALID_HASH", "INVALID_PASSWORD", "CONFLICT");

    private static ApprovedJdbcOperations.Parameter longRule(Predicate<Long> predicate) {
        return new ApprovedJdbcOperations.Parameter("setLong", Long.class, value -> predicate.test((Long) value));
    }
    private static ApprovedJdbcOperations.Parameter textRule(Predicate<String> predicate) {
        return new ApprovedJdbcOperations.Parameter("setString", String.class, value -> predicate.test((String) value));
    }
    private static final ApprovedJdbcOperations.Parameter POSITIVE = longRule(value -> value > 0);
    private static final ApprovedJdbcOperations.Parameter TIME = longRule(value -> value >= 0);
    private static final ApprovedJdbcOperations.Parameter COUNT = new ApprovedJdbcOperations.Parameter(
            "setInt", Integer.class, value -> (int) value >= 1 && (int) value <= 4);
    private static final ApprovedJdbcOperations.Parameter LOGIN = textRule(value -> value.matches("[a-z0-9._-]{1,64}"));
    private static final PasswordHashService HASH_POLICY = new PasswordHashService();
    static boolean validHash(String value) {
        return value != null && value.length() <= 512 && HASH_POLICY.isSupportedHash(value);
    }
    private static final ApprovedJdbcOperations.Parameter HASH = textRule(StaffJdbcSql::validHash);
    private static final ApprovedJdbcOperations.Parameter OPERATION = textRule(OPERATIONS::contains);
    private static final ApprovedJdbcOperations.Parameter REASON = textRule(REASONS::contains);
    private static final ApprovedJdbcOperations.Parameter TARGET = textRule(StaffJdbcSql::validTarget);

    private static boolean validTarget(String value) {
        try { return Long.parseLong(value) > 0 && Long.toString(Long.parseLong(value)).equals(value); }
        catch (NumberFormatException invalid) { return false; }
    }

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var rules = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>(Map.ofEntries(
                Map.entry(BY_ID, List.of(POSITIVE)), Map.entry(BY_LOGIN, List.of(LOGIN)),
                Map.entry(LOCK_BY_ID, List.of(POSITIVE)), Map.entry(SUMMARIES, List.of()),
                Map.entry(CLEAR_FAILURES, List.of(TIME, POSITIVE, POSITIVE, POSITIVE)),
                Map.entry(FAILURE, List.of(COUNT, TIME, POSITIVE, POSITIVE, POSITIVE)),
                Map.entry(LOCK, List.of(TIME, TIME, POSITIVE, POSITIVE, POSITIVE)),
                Map.entry(PASSWORD, List.of(HASH, TIME, POSITIVE, POSITIVE, POSITIVE)),
                Map.entry(AUDIT_SUCCESS, List.of(TIME, POSITIVE, OPERATION, TARGET)),
                Map.entry(AUDIT_DENIAL, List.of(TIME, OPERATION, TARGET, REASON)),
                Map.entry(AUDIT_PASSWORD_MISMATCH, List.of(TIME, POSITIVE, TARGET)),
                Map.entry(AUDIT_UNKNOWN, List.of(TIME)),
                Map.entry(AUDIT_ADMISSION_RATE, List.of(TIME, textRule(StaffJdbcSql::validCount))),
                Map.entry(AUDIT_ADMISSION_BUSY, List.of(TIME, textRule(StaffJdbcSql::validCount)))));
        for (String sql : List.of(AUDIT_SUCCESS, AUDIT_DENIAL, AUDIT_PASSWORD_MISMATCH, AUDIT_UNKNOWN)) {
            var params = new ArrayList<>(rules.get(sql));
            params.add(textRule(StaffJdbcSql::validAddress));
            rules.put(withAddress(sql), List.copyOf(params));
        }
        return Map.copyOf(rules);
    }
    private static boolean validCount(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return false;
        try { return Long.parseLong(value) > 0; }
        catch (NumberFormatException invalid) { return false; }
    }
    static boolean validAddress(String value) {
        if (value == null || value.length() > 45 || !value.matches("[0-9A-Fa-f:.]+")) return false;
        try { InetAddress.ofLiteral(value); return true; }
        catch (IllegalArgumentException invalid) { return false; }
    }
    static String withAddress(String sql) {
        if (!Set.of(AUDIT_SUCCESS, AUDIT_DENIAL, AUDIT_PASSWORD_MISMATCH, AUDIT_UNKNOWN).contains(sql))
            throw new IllegalArgumentException("AUDIT_TEMPLATE_REJECTED");
        return sql.substring(0, sql.length() - "NULL, NULL)".length()) + "?, NULL)";
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
