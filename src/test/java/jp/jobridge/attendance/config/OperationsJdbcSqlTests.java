package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository.*;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.operations.SettingsPolicy.Key;
import org.junit.jupiter.api.Test;

/** DB-free: the operations catalog is closed (one settings UPDATE, one audit INSERT, SELECT lists without free text) and the repositories refuse before touching a connection. */
class OperationsJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(ch -> ch == '?').count(); }
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);

    @Test void everyTemplateHasExactlyOneRulePerPlaceholder() {
        OperationsJdbcSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void closedStatementSetAndNoFreeTextOrPathColumns() {
        OperationsJdbcSql.templates().keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertFalse(s.startsWith("DELETE") || s.contains("DELETE FROM") || s.startsWith("DROP") || s.startsWith("ALTER") || s.startsWith("TRUNCATE") || s.contains("SELECT *"), sql);
            if (s.startsWith("UPDATE")) assertTrue(s.startsWith("UPDATE SETTINGS SET ") && s.contains("WHERE `KEY` = ? AND VERSION = ?"), sql);
            else if (s.startsWith("INSERT")) assertTrue(s.startsWith("INSERT INTO OPERATION_LOGS "), sql);
            else assertTrue(s.startsWith("SELECT"), sql);
            if (s.contains("FROM OPERATION_LOGS WHERE") || s.contains("FROM BACKUP_HISTORY")) {
                assertFalse(s.contains("DETAILS") || s.contains("SOURCE_ADDRESS") || s.contains("REASON_CODE") || s.contains("FILE_NAME") || s.contains("FILE_HASH") || s.contains("FILE_SIZE") || s.contains("ERROR_CODE"), sql);
            }
        });
        assertEquals(9, OperationsJdbcSql.templates().size());
    }
    @Test void applicationCatalogStaysEmpty() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
    }
    @Test void parameterRulesRejectBadValues() {
        var up = OperationsJdbcSql.templates().get(OperationsJdbcSql.SETTING_UPDATE);
        assertFalse(up.get(0).condition().test("maybe")); assertTrue(up.get(0).condition().test("true"));
        assertFalse(up.get(2).condition().test(0L)); assertFalse(up.get(2).condition().test(Long.MAX_VALUE));
        assertFalse(up.get(4).condition().test("OTHER_KEY")); assertTrue(up.get(4).condition().test("NOTIFICATION_SOUND"));
        var audit = OperationsJdbcSql.templates().get(OperationsJdbcSql.AUDIT_SETTINGS);
        assertFalse(audit.get(2).condition().test("x'; DROP TABLE users;--"));
        assertTrue(audit.get(2).condition().test("key=NOTIFICATION_SOUND,before=false,after=true,version=2"));
        assertFalse(OperationsJdbcSql.templates().get(OperationsJdbcSql.AUDIT_BY_RESULT).get(2).condition().test("OTHER"));
    }
    @Test void auditKindVocabularyIsExplicit() {
        assertEquals(AuditKind.AUTHENTICATION, OperationsReadJdbcRepository.kind("LOGIN", null));
        assertEquals(AuditKind.AUTHENTICATION, OperationsReadJdbcRepository.kind("AUTH_ADMISSION_REJECTED", null));
        assertEquals(AuditKind.QR, OperationsReadJdbcRepository.kind("QR_GUARD_INITIALIZED", "TERMINAL"));
        assertEquals(AuditKind.STAFF, OperationsReadJdbcRepository.kind("STAFF_CREATE", "STAFF"));
        assertEquals(AuditKind.USER, OperationsReadJdbcRepository.kind("USER_QR_REVOKE_ON_STATUS", "USER"));
        assertEquals(AuditKind.SCHEDULE, OperationsReadJdbcRepository.kind("SCHEDULE_UPDATE", "SCHEDULE"));
        assertEquals(AuditKind.ATTENDANCE, OperationsReadJdbcRepository.kind("ATTENDANCE_RESTORE", "ATTENDANCE"));
        assertEquals(AuditKind.SETTINGS, OperationsReadJdbcRepository.kind("SETTINGS_CHANGE", "SETTINGS"));
        assertEquals(AuditKind.OTHER_REDACTED, OperationsReadJdbcRepository.kind("STAFF_CREATE", "USER"));
        assertEquals(AuditKind.OTHER_REDACTED, OperationsReadJdbcRepository.kind("anything else", "x"));
        assertEquals(AuditKind.OTHER_REDACTED, OperationsReadJdbcRepository.kind(null, null));
    }
    @Test void readsRefuseBeforeAnyConnection() {
        var source = mock(ValidatingDataSource.class);
        var repo = new OperationsReadJdbcRepository(source, null);
        Instant now = Instant.now();
        var q = new AuditQuery(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2), null, null);
        assertEquals(State.DENIED, repo.settings(null, now).state());
        assertEquals(State.DENIED, repo.settings(admin, null).state());
        assertEquals(State.DENIED, repo.audit(admin, null, now).state());
        assertEquals(State.DENIED, repo.audit(null, q, now).state());
        assertEquals(State.DENIED, repo.backups(new StaffPrincipal(0, StaffRole.ADMIN, 1, false), now).state());
        verifyNoInteractions(source);
    }
    @Test void readFailureIsUnavailable() throws Exception {
        var source = mock(ValidatingDataSource.class);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new SQLException("x"));
        var repo = new OperationsReadJdbcRepository(source, null);
        var q = new AuditQuery(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 2), null, null);
        assertEquals(State.UNAVAILABLE, repo.settings(admin, Instant.now()).state());
        assertEquals(State.UNAVAILABLE, repo.audit(admin, q, Instant.now()).state());
        assertEquals(State.UNAVAILABLE, repo.backups(admin, Instant.now()).state());
    }
    @Test void writeRefusesBeforeConnectionAndClassifiesFailures() throws Exception {
        var source = mock(ValidatingDataSource.class);
        var repo = new SettingsJdbcRepository(source, Clock.systemUTC());
        Instant now = Instant.now();
        assertEquals(SettingsRepository.Outcome.NOT_STARTED, repo.change(null));
        assertEquals(SettingsRepository.Outcome.NOT_STARTED, repo.change(new SettingsRepository.Update(Key.NOTIFICATION_SOUND, true, 0, admin, now)));
        assertEquals(SettingsRepository.Outcome.NOT_STARTED, repo.change(new SettingsRepository.Update(Key.NOTIFICATION_SOUND, true, 1, null, now)));
        assertEquals(SettingsRepository.Outcome.NOT_STARTED, repo.change(new SettingsRepository.Update(Key.NOTIFICATION_SOUND, true, 1, admin, null)));
        verifyNoInteractions(source);
        var failure = new IllegalStateException("x");
        failure.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(failure);
        assertEquals(SettingsRepository.Outcome.ROLLED_BACK, repo.change(new SettingsRepository.Update(Key.NOTIFICATION_SOUND, true, 1, admin, now)));
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new IllegalStateException("unclassified"));
        assertEquals(SettingsRepository.Outcome.UNKNOWN, repo.change(new SettingsRepository.Update(Key.NOTIFICATION_SOUND, true, 1, admin, now)));
    }
}
