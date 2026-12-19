package jp.jobridge.attendance.config;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** QR-IMPL21 (candidate, unwired): the read-only statements behind the start-up evidence of the local-integration entry.
 * They only count; nothing is returned that could contain data. */
final class LocalIntegrationChecksSql {
    private LocalIntegrationChecksSql() {}
    static final String TABLE_COUNT = "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE = 'BASE TABLE'";
    static final String COLUMN_COUNT = "SELECT COUNT(*) FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ?";
    static final String PENDING_GUARDS = "SELECT COUNT(*) FROM qr_terminal_guard WHERE pending_request_hash IS NOT NULL";
    static final String NON_INITIAL_STOPS = "SELECT COUNT(*) FROM qr_terminal_guard WHERE guard_state = 'BLOCKED' AND stop_reason <> 'INITIAL'";
    static final String DB_TIME_MS = "SELECT CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS UNSIGNED)";

    private static final ApprovedJdbcOperations.Parameter SCHEMA = new ApprovedJdbcOperations.Parameter("setString", String.class,
            value -> LocalIntegrationTarget.SCHEMA.equals(value));

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var m = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        m.put(TABLE_COUNT, List.of(SCHEMA));
        m.put(COLUMN_COUNT, List.of(SCHEMA));
        m.put(PENDING_GUARDS, List.of());
        m.put(NON_INITIAL_STOPS, List.of());
        m.put(DB_TIME_MS, List.of());
        return Map.copyOf(m);
    }
}
