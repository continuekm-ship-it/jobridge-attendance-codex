package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.regex.Pattern;
import jp.jobridge.attendance.repository.QrGuardRepository.Audit;
import org.junit.jupiter.api.Test;

/** QR-IMPL01 stage 1: the unwired guard SQL catalog only. No DB. */
class QrJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(c -> c == '?').count(); }

    @Test void catalogHasExactlyTheGuardTemplates() {
        assertEquals(4 + 4 + 16, QrJdbcSql.templates().size());
        assertNotNull(QrJdbcSql.catalog());
    }
    @Test void everyTemplateHasMatchingParameterRules() {
        QrJdbcSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void noWildcardNoDeleteNoDdl() {
        QrJdbcSql.templates().keySet().forEach(sql -> {
            assertFalse(sql.contains("*"), sql);
            assertFalse(Pattern.compile("(?i)\\b(DELETE|DROP|ALTER|TRUNCATE|GRANT|INSERT INTO (?!operation_logs))").matcher(sql).find(), sql);
        });
    }
    @Test void locksAreExplicitAndOrderedTerminalThenGuardTables() {
        assertTrue(QrJdbcSql.TERMINAL_EXCLUSIVE.endsWith("FOR UPDATE"));
        assertTrue(QrJdbcSql.GUARD_EXCLUSIVE.endsWith("FOR UPDATE"));
        assertTrue(QrJdbcSql.TERMINAL_SHARED.endsWith("LOCK IN SHARE MODE"));
        assertTrue(QrJdbcSql.GUARD_SHARED.endsWith("LOCK IN SHARE MODE"));
    }
    @Test void transitionAlwaysComparesVersionAndTimeAndIncrementsOnce() {
        for (boolean a : new boolean[] {false, true}) for (boolean b : new boolean[] {false, true})
            for (boolean c : new boolean[] {false, true}) for (boolean d : new boolean[] {false, true}) {
                String sql = QrJdbcSql.transition(a, b, c, d);
                assertTrue(sql.contains("version = version + 1"));
                assertTrue(sql.contains("AND guard_state = ? AND version = ? AND updated_at_epoch_ms = ?"));
                assertEquals(c, sql.contains("pending_request_hash = ? AND"));
                assertEquals(!c, sql.contains("pending_request_hash IS NULL AND"));
            }
    }
    @Test void auditVocabularyIsFixedAndExcludesAdministratorReconcile() {
        for (Audit a : new Audit[] {Audit.RESERVED, Audit.PROCESSING, Audit.RESULT_READY, Audit.ACKNOWLEDGED})
            assertTrue(QrJdbcSql.audit(a).contains("'QR_GUARD_" + a.name() + "'"));
        assertThrows(IllegalArgumentException.class, () -> QrJdbcSql.audit(Audit.ADMIN_RECONCILED));
    }
    @Test void parameterRulesRejectBadValues() {
        var rules = QrJdbcSql.templates().get(QrJdbcSql.GUARD_EXCLUSIVE);
        assertTrue(rules.get(0).condition().test(1L));
        assertFalse(rules.get(0).condition().test(0L));
        var transition = QrJdbcSql.templates().get(QrJdbcSql.transition(true, false, false, false));
        assertFalse(transition.get(0).condition().test("OTHER"));
        assertTrue(transition.get(0).condition().test("RESERVED"));
        assertFalse(transition.get(1).condition().test("ABC"));
        assertFalse(transition.get(1).condition().test("A".repeat(64)));
        assertTrue(transition.get(1).condition().test("a".repeat(64)));
    }
}
