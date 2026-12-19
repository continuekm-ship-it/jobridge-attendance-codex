package jp.jobridge.attendance.config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.repository.QrGuardRepository.Audit;

/** QR-IMPL01 stage 1 candidate catalog (terminal guard only). Not registered with APPLICATION or Spring.
 * Depends on the candidate table docs/candidates/V006__create_qr_terminal_guard.sql (not yet on the Flyway path). */
final class QrJdbcSql {
    private QrJdbcSql() {}

    private static final String TERMINAL_COLUMNS = "id, terminal_name, token_hash, is_active, issued_at_epoch_ms, "
            + "expires_at_epoch_ms, registered_by_staff_id, revoked_at_epoch_ms, revoked_by_staff_id, version";
    private static final String GUARD_COLUMNS = "terminal_id, guard_state, pending_request_hash, pending_fingerprint, "
            + "pending_since_epoch_ms, stop_reason, updated_at_epoch_ms, version";
    static final String TERMINAL_EXCLUSIVE = "SELECT " + TERMINAL_COLUMNS + " FROM terminals WHERE id = ? FOR UPDATE";
    static final String TERMINAL_SHARED = "SELECT " + TERMINAL_COLUMNS + " FROM terminals WHERE id = ? LOCK IN SHARE MODE";
    static final String GUARD_EXCLUSIVE = "SELECT " + GUARD_COLUMNS + " FROM qr_terminal_guard WHERE terminal_id = ? FOR UPDATE";
    static final String GUARD_SHARED = "SELECT " + GUARD_COLUMNS + " FROM qr_terminal_guard WHERE terminal_id = ? LOCK IN SHARE MODE";

    private static final String AUDIT = "INSERT INTO operation_logs (operated_at_epoch_ms, actor_type, actor_id, "
            + "operation_type, target_type, target_id, result, reason_code, source_address, details) VALUES (?, 'TERMINAL', ?, '";
    private static final String AUDIT_TAIL = "', 'TERMINAL', ?, 'SUCCESS', NULL, NULL, NULL)";

    /** Fixed vocabulary; ADMIN_RECONCILED is intentionally absent in stage 1 (no trusted administrator evidence yet). */
    static String audit(Audit audit) {
        return switch (audit) {
            case RESERVED, PROCESSING, RESULT_READY, ACKNOWLEDGED -> AUDIT + "QR_GUARD_" + audit.name() + AUDIT_TAIL;
            default -> throw new IllegalArgumentException("AUDIT_TEMPLATE_REJECTED");
        };
    }

    /** Shape of the pending triple / stop reason: PRESENT = bound parameters, ABSENT = SQL NULL literal(s). */
    static String transition(boolean nextPending, boolean nextReason, boolean expectedPending, boolean expectedReason) {
        return "UPDATE qr_terminal_guard SET guard_state = ?, "
                + (nextPending ? "pending_request_hash = ?, pending_fingerprint = ?, pending_since_epoch_ms = ?, "
                               : "pending_request_hash = NULL, pending_fingerprint = NULL, pending_since_epoch_ms = NULL, ")
                + (nextReason ? "stop_reason = ?, " : "stop_reason = NULL, ")
                + "updated_at_epoch_ms = ?, version = version + 1 "
                + "WHERE terminal_id = ? AND guard_state = ? AND version = ? AND updated_at_epoch_ms = ? AND "
                + (expectedPending ? "pending_request_hash = ? AND pending_fingerprint = ? AND pending_since_epoch_ms = ?"
                                   : "pending_request_hash IS NULL AND pending_fingerprint IS NULL AND pending_since_epoch_ms IS NULL")
                + (expectedReason ? " AND stop_reason = ?" : " AND stop_reason IS NULL");
    }
    static String transition(QrTerminalGuard expected, QrTerminalGuard next) {
        return transition(next.pendingRequestHash() != null, next.stopReason() != null,
                expected.pendingRequestHash() != null, expected.stopReason() != null);
    }

    private static ApprovedJdbcOperations.Parameter longRule(Predicate<Long> predicate) {
        return new ApprovedJdbcOperations.Parameter("setLong", Long.class, value -> predicate.test((Long) value));
    }
    private static ApprovedJdbcOperations.Parameter textRule(Predicate<String> predicate) {
        return new ApprovedJdbcOperations.Parameter("setString", String.class, value -> predicate.test((String) value));
    }
    private static final ApprovedJdbcOperations.Parameter POSITIVE = longRule(value -> value > 0);
    private static final ApprovedJdbcOperations.Parameter TIME = longRule(value -> value >= 0);
    private static final ApprovedJdbcOperations.Parameter HASH = textRule(value -> value.matches("[0-9a-f]{64}"));
    private static final Set<String> STATES = Set.of("READY", "RESERVED", "PROCESSING", "RESULT_READY", "BLOCKED");
    private static final Set<String> REASONS = Set.of("INITIAL", "INCONSISTENT", "UNCERTAIN", "RECOVERY", "ADMINISTRATOR");
    private static final ApprovedJdbcOperations.Parameter STATE = textRule(STATES::contains);
    private static final ApprovedJdbcOperations.Parameter REASON = textRule(REASONS::contains);
    private static final ApprovedJdbcOperations.Parameter TARGET = textRule(value -> {
        try { return Long.parseLong(value) > 0 && Long.toString(Long.parseLong(value)).equals(value); }
        catch (NumberFormatException invalid) { return false; }
    });

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var rules = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        for (String sql : List.of(TERMINAL_EXCLUSIVE, TERMINAL_SHARED, GUARD_EXCLUSIVE, GUARD_SHARED))
            rules.put(sql, List.of(POSITIVE));
        for (Audit audit : List.of(Audit.RESERVED, Audit.PROCESSING, Audit.RESULT_READY, Audit.ACKNOWLEDGED))
            rules.put(audit(audit), List.of(TIME, POSITIVE, TARGET));
        for (boolean nextPending : new boolean[] {false, true})
            for (boolean nextReason : new boolean[] {false, true})
                for (boolean expectedPending : new boolean[] {false, true})
                    for (boolean expectedReason : new boolean[] {false, true}) {
                        var params = new ArrayList<ApprovedJdbcOperations.Parameter>();
                        params.add(STATE);
                        if (nextPending) params.addAll(List.of(HASH, HASH, TIME));
                        if (nextReason) params.add(REASON);
                        params.addAll(List.of(TIME, POSITIVE, STATE, POSITIVE, TIME));
                        if (expectedPending) params.addAll(List.of(HASH, HASH, TIME));
                        if (expectedReason) params.add(REASON);
                        rules.put(transition(nextPending, nextReason, expectedPending, expectedReason), List.copyOf(params));
                    }
        return Map.copyOf(rules);
    }
    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
