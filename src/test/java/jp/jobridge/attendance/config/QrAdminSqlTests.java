package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** QR-IMPL04: administrator/initial-row SQL catalog only. No DB. */
class QrAdminSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(c -> c == '?').count(); }

    @Test void catalogIsExactAndDisjointFromTheOtherQrCatalogs() {
        assertEquals(10, QrAdminSql.templates().size());
        QrAdminSql.templates().keySet().forEach(sql -> {
            assertFalse(QrJdbcSql.templates().containsKey(sql), sql);
            assertFalse(QrPunchSql.templates().containsKey(sql), sql);
        });
        assertNotNull(QrAdminSql.catalog());
    }
    @Test void parameterRulesMatchPlaceholdersAndNoDangerousSql() {
        QrAdminSql.templates().forEach((sql, rules) -> {
            assertEquals(placeholders(sql), rules.size(), sql);
            assertFalse(sql.contains("*"), sql);
            assertFalse(Pattern.compile("(?i)\\b(DELETE|DROP|ALTER|TRUNCATE|GRANT|REPLACE|ON DUPLICATE)\\b").matcher(sql).find(), sql);
        });
    }
    @Test void evidenceReadsAreLockedSharedAndAdministratorRowIsLockedForUpdate() {
        assertTrue(QrAdminSql.STAFF_LOCK.endsWith("FOR UPDATE"));
        for (String sql : new String[] {QrAdminSql.PENDING_RESULT, QrAdminSql.ATTENDANCE_SINCE, QrAdminSql.SCAN_SINCE,
                QrAdminSql.ATTENDANCE_BY_ID, QrAdminSql.SCAN_BY_USER}) assertTrue(sql.endsWith("LOCK IN SHARE MODE"), sql);
    }
    @Test void initialGuardRowIsBlockedInitialVersionOne() {
        assertTrue(QrAdminSql.GUARD_INSERT_INITIAL.contains("'BLOCKED', NULL, NULL, NULL, 'INITIAL', ?, 1)"));
    }
    @Test void reasonCodeAndOperationVocabularyAreClosed() {
        assertTrue(QrAdminSql.validReasonCode("INITIAL_ACTIVATION"));
        assertFalse(QrAdminSql.validReasonCode("lower"));
        assertFalse(QrAdminSql.validReasonCode("A B"));
        assertFalse(QrAdminSql.validReasonCode(null));
        var audit = QrAdminSql.templates().get(QrAdminSql.AUDIT_AT);
        assertTrue(audit.get(0).condition().test("QR_GUARD_RESERVED"));
        assertFalse(audit.get(0).condition().test("OTHER"));
        assertFalse(audit.get(1).condition().test("07"));
    }
    @Test void requestHashExpressionMatchesTheJavaDerivationPrefix() {
        assertTrue(QrAdminSql.PENDING_RESULT.contains("'JOBRIDGE:QR:GUARD-REQUEST:V1', CHAR(0), request_id), 256"));
    }
}
