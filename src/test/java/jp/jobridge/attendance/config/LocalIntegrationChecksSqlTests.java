package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

/** QR-IMPL21 DB-free: the start-up check statements are five read-only counts, pinned to the fixed schema. */
class LocalIntegrationChecksSqlTests {
    @Test void onlyReadOnlyCounts() {
        var t = LocalIntegrationChecksSql.templates();
        assertEquals(5, t.size());
        t.forEach((sql, rules) -> {
            assertTrue(sql.startsWith("SELECT "), sql);
            assertFalse(sql.contains("SELECT *"), sql);
            assertEquals(sql.chars().filter(ch -> ch == '?').count(), rules.size(), sql);
        });
    }
    @Test void schemaRuleAcceptsOnlyTheFixedSchema() {
        var rule = LocalIntegrationChecksSql.templates().get(LocalIntegrationChecksSql.TABLE_COUNT).get(0);
        assertTrue(rule.condition().test(LocalIntegrationTarget.SCHEMA));
        assertFalse(rule.condition().test("mysql")); assertFalse(rule.condition().test("jobridge_attendance_cd_it")); assertFalse(rule.condition().test(null));
    }
    @Test void unionCatalogContainsThem() {
        assertTrue(LocalIntegrationCatalog.templates().keySet().containsAll(LocalIntegrationChecksSql.templates().keySet()));
    }
}
