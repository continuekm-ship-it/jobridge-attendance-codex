package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** DB-free: the local-integration SQL set is exactly the union of the reviewed catalogs, closed to anything else, and the default catalog stays empty. */
class LocalIntegrationCatalogTests {
    @Test void everySourceStatementIsPresentWithTheSameRuleCountAndNothingElse() {
        var union = LocalIntegrationCatalog.templates();
        var all = new java.util.HashSet<String>();
        for (var source : LocalIntegrationCatalog.sources()) {
            source.forEach((sql, rules) -> { all.add(sql); assertEquals(rules.size(), union.get(sql).size(), sql); });
        }
        assertEquals(all, union.keySet());
        assertTrue(union.size() > 100, "unexpectedly small union: " + union.size());
    }
    @Test void onlyReadStatementsAreSharedBetweenCatalogs() {
        var seen = new java.util.HashSet<String>();
        for (var source : LocalIntegrationCatalog.sources()) {
            source.keySet().forEach(sql -> { if (!seen.add(sql)) assertTrue(sql.startsWith("SELECT"), "shared non-read statement: " + sql); });
        }
    }
    @Test void nothingDestructiveAndNoSelectStar() {
        LocalIntegrationCatalog.templates().keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertFalse(s.startsWith("DROP") || s.startsWith("ALTER") || s.startsWith("TRUNCATE") || s.startsWith("CREATE") || s.startsWith("GRANT") || s.contains("SELECT *"), sql);
            assertFalse(s.startsWith("DELETE") || s.contains("DELETE FROM"), sql);
        });
    }
    @Test void duplicateStatementsKeepTheStrictestRule() {
        var union = LocalIntegrationCatalog.templates();
        var staff = union.get(UserJdbcSql.STAFF_READ);
        assertEquals(1, staff.size());
        assertFalse(staff.get(0).condition().test(0L));
        assertTrue(staff.get(0).condition().test(7L));
        var setting = union.get(OperationsJdbcSql.SETTING_UPDATE);
        assertFalse(setting.get(0).condition().test("maybe"));
        assertFalse(setting.get(4).condition().test("OTHER"));
    }
    @Test void applicationCatalogStaysEmptyAndUnionIsNotRegistered() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
        assertNotNull(LocalIntegrationCatalog.catalog());
    }
}
