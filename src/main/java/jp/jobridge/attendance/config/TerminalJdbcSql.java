package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import jp.jobridge.attendance.model.Terminal;

/** QR-IMPL20 (slice 6c-1) candidate catalog for terminal registration / reissue / revocation. Not registered with APPLICATION or Spring.
 * Nullable columns are never bound: registration omits the revoked columns, revocation sets them. The initial guard row is inserted by
 * {@link QrAdminJdbc#insertInitialGuard} inside the same transaction (its statements belong to the QR admin catalog). */
final class TerminalJdbcSql {
    private TerminalJdbcSql() {}
    static final String STAFF_LOCK = UserJdbcSql.STAFF_LOCK;
    static final String TERMINAL_LOCK = QrJdbcSql.TERMINAL_EXCLUSIVE;
    static final String LAST_ID = UserJdbcSql.LAST_ID;
    static final String INSERT = "INSERT INTO terminals (terminal_name, token_hash, is_active, issued_at_epoch_ms, expires_at_epoch_ms, registered_by_staff_id, version) "
            + "VALUES (?, ?, 1, ?, ?, ?, 1)";
    static final String REISSUE = "UPDATE terminals SET token_hash = ?, issued_at_epoch_ms = ?, expires_at_epoch_ms = ?, version = ? "
            + "WHERE id = ? AND version = ? AND is_active = 1 AND token_hash = ?";
    static final String REVOKE = "UPDATE terminals SET is_active = 0, revoked_at_epoch_ms = ?, revoked_by_staff_id = ?, version = ? "
            + "WHERE id = ? AND version = ? AND is_active = 1 AND token_hash = ?";
    static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, operation_type, target_type, target_id, result, reason_code, source_address, details) "
            + "VALUES (?, 'STAFF', ?, ?, 'TERMINAL', ?, 'SUCCESS', NULL, NULL, NULL)";
    static final Set<String> OPERATIONS = Set.of("TERMINAL_REGISTER", "TERMINAL_REISSUE", "TERMINAL_REVOKE");

    private static ApprovedJdbcOperations.Parameter lng(Predicate<Long> p) { return new ApprovedJdbcOperations.Parameter("setLong", Long.class, v -> p.test((Long) v)); }
    private static ApprovedJdbcOperations.Parameter txt(Predicate<String> p) { return new ApprovedJdbcOperations.Parameter("setString", String.class, v -> p.test((String) v)); }
    private static final ApprovedJdbcOperations.Parameter POS = lng(v -> v > 0), TIME = lng(v -> v >= 0),
            NAME = txt(Terminal::validName), HASH = txt(Terminal::validHash), OP = txt(OPERATIONS::contains),
            TARGET = txt(s -> s != null && s.matches("[1-9][0-9]{0,18}"));

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(STAFF_LOCK, List.of(POS));
        m.put(TERMINAL_LOCK, List.of(POS));
        m.put(LAST_ID, List.of());
        m.put(INSERT, List.of(NAME, HASH, TIME, TIME, POS));
        m.put(REISSUE, List.of(HASH, TIME, TIME, POS, POS, POS, HASH));
        m.put(REVOKE, List.of(TIME, POS, POS, POS, POS, HASH));
        m.put(AUDIT, List.of(TIME, POS, OP, TARGET));
        return Map.copyOf(m);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
