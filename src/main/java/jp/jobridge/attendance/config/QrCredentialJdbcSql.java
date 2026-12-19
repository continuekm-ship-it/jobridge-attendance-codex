package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** QR-IMPL20 (slice 6c-2) candidate catalog for issuing / reissuing / revoking a user's QR credential. Not registered with APPLICATION or Spring.
 * No NULL is bound. The audit target is the credential id; the token hash is never part of any audit or result. */
final class QrCredentialJdbcSql {
    private QrCredentialJdbcSql() {}
    static final String STAFF_LOCK = UserJdbcSql.STAFF_LOCK;
    static final String USER_LOCK = UserJdbcSql.USER_LOCK;
    static final String LAST_ID = UserJdbcSql.LAST_ID;
    static final String ACTIVE_LOCK = "SELECT id, user_id, token_hash, issued_at_epoch_ms FROM qr_credentials WHERE user_id = ? AND revoked_at_epoch_ms IS NULL FOR UPDATE";
    static final String INSERT = "INSERT INTO qr_credentials (user_id, token_hash, issued_at_epoch_ms, issued_by_staff_id) VALUES (?, ?, ?, ?)";
    static final String REVOKE = "UPDATE qr_credentials SET revoked_at_epoch_ms = ?, revoked_by_staff_id = ? WHERE id = ? AND user_id = ? AND token_hash = ? AND revoked_at_epoch_ms IS NULL";
    static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) "
            + "VALUES (?, 'STAFF', ?, ?, 'QR_CREDENTIAL', ?, 'SUCCESS', NULL, NULL, NULL)";
    static final Set<String> OPERATIONS = Set.of("QR_ISSUE", "QR_REISSUE", "QR_REVOKE");

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), TIME = lng(v -> v >= 0),
            HASH = txt(s -> s != null && s.matches("[0-9a-f]{64}")), OP = txt(OPERATIONS::contains),
            TARGET = txt(s -> s != null && s.matches("[1-9][0-9]{0,18}"));

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_LOCK, List.of(POS));
        m.put(USER_LOCK, List.of(POS));
        m.put(LAST_ID, List.of());
        m.put(ACTIVE_LOCK, List.of(POS));
        m.put(INSERT, List.of(POS, HASH, TIME, POS));
        m.put(REVOKE, List.of(TIME, POS, POS, POS, HASH));
        m.put(AUDIT, List.of(TIME, POS, OP, TARGET));
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
