package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** QR-IMPL02 stage 2: the unwired punch SQL catalog only. No DB. */
class QrPunchSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(c -> c == '?').count(); }

    @Test void catalogHasExactlyThePunchTemplatesAndDoesNotCollideWithGuard() {
        assertEquals(15 + 4, QrPunchSql.templates().size());
        QrPunchSql.templates().keySet().forEach(sql -> assertFalse(QrJdbcSql.templates().containsKey(sql), sql));
        assertNotNull(QrPunchSql.catalog());
    }
    @Test void everyTemplateHasMatchingParameterRules() {
        QrPunchSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void noWildcardNoDeleteNoDdlNoUpsert() {
        QrPunchSql.templates().keySet().forEach(sql -> {
            assertFalse(sql.contains("*"), sql);
            assertFalse(Pattern.compile("(?i)\\b(DELETE|DROP|ALTER|TRUNCATE|GRANT|REPLACE|ON DUPLICATE|MERGE)\\b").matcher(sql).find(), sql);
        });
    }
    @Test void businessRowsAreLockedAndWritesAreVersionedOrInsertOnly() {
        for (String sql : new String[] {QrPunchSql.REQUEST_LOCK, QrPunchSql.USER_LOCK, QrPunchSql.CREDENTIAL_LOCK,
                QrPunchSql.SCAN_LOCK, QrPunchSql.ATTENDANCE_LOCK}) assertTrue(sql.endsWith("FOR UPDATE"), sql);
        for (String sql : new String[] {QrPunchSql.BASE_READ, QrPunchSql.DAILY_READ, QrPunchSql.REQUEST_READ})
            assertTrue(sql.endsWith("LOCK IN SHARE MODE"), sql);
        assertTrue(QrPunchSql.ATTENDANCE_CHECKOUT.contains("version = ? AND updated_at_epoch_ms = ?"));
        assertTrue(QrPunchSql.ATTENDANCE_CHECKOUT.contains("actual_end_at_epoch_s IS NULL"));
        assertTrue(QrPunchSql.SCAN_UPDATE.contains("last_success_at_epoch_ms = ?"));
        assertTrue(QrPunchSql.REQUEST_INSERT_REJECT.contains("NULL, ?, NULL, NULL, ?, NULL"));
    }
    @Test void attendanceInsertNeverWritesStaffOrGeneratedColumn() {
        for (boolean s : new boolean[] {false, true}) for (boolean e : new boolean[] {false, true}) {
            String sql = QrPunchSql.attendanceInsert(s, e);
            assertFalse(sql.contains("active_slot"));
            assertTrue(sql.contains("'QR'"));
            assertTrue(sql.contains("NULL, NULL, 'QR', NULL, NULL, NULL, NULL, ?, 0"));
        }
    }
    @Test void parameterRulesRejectBadValues() {
        var insert = QrPunchSql.templates().get(QrPunchSql.attendanceInsert(true, true));
        assertTrue(insert.get(1).condition().test("2026-12-19"));
        assertFalse(insert.get(1).condition().test("2026-13-19"));
        assertTrue(insert.get(2).condition().test("09:00:00"));
        assertFalse(insert.get(2).condition().test("09:00:30"));
        assertFalse(insert.get(4).condition().test("CORRECTION"));
        var reject = QrPunchSql.templates().get(QrPunchSql.REQUEST_INSERT_REJECT);
        assertTrue(reject.get(4).condition().test("COOLDOWN"));
        assertFalse(reject.get(4).condition().test("SUCCESS"));
        var success = QrPunchSql.templates().get(QrPunchSql.REQUEST_INSERT_SUCCESS);
        assertFalse(success.get(5).condition().test("OTHER"));
        assertFalse(success.get(8).condition().test(" "));
    }
}
