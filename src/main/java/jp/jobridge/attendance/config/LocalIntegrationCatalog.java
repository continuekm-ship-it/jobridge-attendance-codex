package jp.jobridge.attendance.config;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** QR-IMPL17 (candidate, unwired): the SQL set that a separately approved local-integration entry would register, built ONLY from the already
 * reviewed per-slice catalogs. Nothing here is registered with APPLICATION or Spring, so the default application stays closed.
 * A statement that appears in several catalogs keeps the strictest parameter rule (every source rule must accept the value); differing parameter
 * counts, setters or types are a build-time error. No new statement text is introduced in this class. */
final class LocalIntegrationCatalog {
    private LocalIntegrationCatalog() {}

    static List<Map<String, List<ApprovedJdbcOperations.Parameter>>> sources() {
        return List.of(StaffManagementSql.combinedTemplates(), QrJdbcSql.templates(), QrPunchSql.templates(), QrAdminSql.templates(),
                UserJdbcSql.templates(), ScheduleJdbcSql.templates(), AttendanceJdbcSql.templates(), ReadModelJdbcSql.templates(), OperationsJdbcSql.templates(),
                TerminalJdbcSql.templates(), QrCredentialJdbcSql.templates(), LocalIntegrationChecksSql.templates());
    }

    static Map<String, List<ApprovedJdbcOperations.Parameter>> templates() {
        var merged = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        for (var source : sources()) {
            source.forEach((sql, rules) -> merged.merge(sql, rules, LocalIntegrationCatalog::strictest));
        }
        var copy = new HashMap<String, List<ApprovedJdbcOperations.Parameter>>();
        merged.forEach((sql, rules) -> copy.put(sql, List.copyOf(rules)));
        return Map.copyOf(copy);
    }

    private static List<ApprovedJdbcOperations.Parameter> strictest(List<ApprovedJdbcOperations.Parameter> a, List<ApprovedJdbcOperations.Parameter> b) {
        if (a.size() != b.size()) throw new IllegalStateException("LOCAL_CATALOG_RULE_COUNT_CONFLICT");
        var out = new ArrayList<ApprovedJdbcOperations.Parameter>();
        for (int i = 0; i < a.size(); i++) {
            var x = a.get(i); var y = b.get(i);
            if (!x.setter().equals(y.setter()) || !x.type().equals(y.type())) throw new IllegalStateException("LOCAL_CATALOG_RULE_TYPE_CONFLICT");
            out.add(x == y ? x : new ApprovedJdbcOperations.Parameter(x.setter(), x.type(), v -> x.condition().test(v) && y.condition().test(v)));
        }
        return out;
    }

    static ApprovedJdbcOperations catalog() { return new ApprovedJdbcOperations(templates()); }
}
