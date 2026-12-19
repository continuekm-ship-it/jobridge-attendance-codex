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
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AttendanceRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Command;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Operation;
import org.junit.jupiter.api.Test;

/** DB-free: the attendance SQL catalog is closed (no physical delete, no QR/terminal writes) and the repository refuses before touching a connection. */
class AttendanceJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(ch -> ch == '?').count(); }
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final Command delete = new Command(Operation.DELETE, 1, LocalDate.of(2026, 12, 1), 5, 1, null, "reason");
    private final AttendanceRepository.WriteGuard guard = (s, t) -> AttendanceRepository.Gate.reject(Status.DENIED);

    @Test void everyTemplateHasExactlyOneRulePerPlaceholder() {
        AttendanceJdbcSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void noPhysicalDeleteNoQrOrTerminalWritesNoGeneratedColumn() {
        AttendanceJdbcSql.templates().keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertFalse(s.startsWith("DELETE") || s.contains("DELETE FROM") || s.startsWith("DROP") || s.startsWith("ALTER") || s.startsWith("TRUNCATE"), sql);
            assertFalse(s.contains("SELECT *"), sql);
            assertFalse(s.contains("ACTIVE_SLOT"), sql);
            if (s.startsWith("UPDATE")) {
                assertTrue(s.startsWith("UPDATE ATTENDANCE SET "), sql);
                assertTrue(s.contains(" WHERE ID = ? AND USER_ID = ? AND VERSION = ? AND IS_DELETED = "), sql);
                assertFalse(s.contains("TERMINAL_ID") || s.contains("START_METHOD = 'QR'") || s.contains("END_METHOD = 'QR'"), sql);
            }
            if (!s.startsWith("SELECT") && !s.startsWith("UPDATE")) assertTrue(s.startsWith("INSERT INTO ATTENDANCE ") || s.startsWith("INSERT INTO ATTENDANCE_HISTORY ")
                    || s.startsWith("INSERT INTO OPERATION_LOGS "), sql);
        });
    }
    @Test void insertNeverSetsATerminalAndStartsAtVersionOne() {
        assertTrue(AttendanceJdbcSql.INSERT.contains("NULL, 0, NULL, NULL, 1, ?, ?)"));
    }
    @Test void applicationCatalogStaysEmpty() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
    }
    @Test void parameterRulesRejectBadValues() {
        var ins = AttendanceJdbcSql.templates().get(AttendanceJdbcSql.INSERT);
        assertFalse(ins.get(2).condition().test("PRESENT"));
        assertFalse(ins.get(3).condition().test("25:00:00"));
        assertTrue(ins.get(3).condition().test("") && ins.get(3).condition().test("09:05:00"));
        assertFalse(ins.get(6).condition().test(-2L));
        assertTrue(ins.get(6).condition().test(-1L));
        assertFalse(ins.get(9).condition().test("TERMINAL"));
        var audit = AttendanceJdbcSql.templates().get(AttendanceJdbcSql.AUDIT_SUCCESS);
        assertFalse(audit.get(2).condition().test("USER_CREATE"));
        assertFalse(audit.get(4).condition().test("x'; DROP TABLE users;--"));
        assertTrue(audit.get(4).condition().test("warnings=CORRECTION,SAME_TIME"));
        var hist = AttendanceJdbcSql.templates().get(AttendanceJdbcSql.HISTORY_INSERT);
        assertFalse(hist.get(3).condition().test("not json"));
        assertTrue(hist.get(2).condition().test("") && hist.get(3).condition().test("{\"a\":1}"));
    }
    @Test void refusesBeforeAnyConnectionOnBadArguments() {
        var source = mock(ValidatingDataSource.class);
        var repo = new AttendanceJdbcRepository(source, Clock.systemUTC());
        Instant now = Instant.now();
        assertEquals(Status.INPUT_INVALID, repo.change(null, delete, now, null, guard).status());
        assertEquals(Status.INPUT_INVALID, repo.change(admin, null, now, null, guard).status());
        assertEquals(Status.INPUT_INVALID, repo.change(admin, delete, null, null, guard).status());
        assertEquals(Status.INPUT_INVALID, repo.change(admin, delete, now, null, null).status());
        assertEquals(Status.INPUT_INVALID, repo.detail(admin, 0, now).status());
        assertEquals(Status.INPUT_INVALID, repo.history(null, 1, now).status());
        assertEquals(Status.INPUT_INVALID, repo.list(admin, null, now).status());
        verifyNoInteractions(source);
    }
    @Test void readFailureIsUnavailable() throws Exception {
        var source = mock(ValidatingDataSource.class);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new SQLException("x"));
        var repo = new AttendanceJdbcRepository(source, Clock.systemUTC());
        assertEquals(Status.UNAVAILABLE, repo.detail(admin, 1, Instant.now()).status());
        assertEquals(Status.UNAVAILABLE, repo.history(admin, 1, Instant.now()).status());
        assertEquals(Status.UNAVAILABLE, repo.list(admin, new AttendanceRepository.ListCriteria(LocalDate.of(2026, 12, 1), false, null, 1), Instant.now()).status());
        assertEquals(Status.UNAVAILABLE, repo.read(admin, delete, Instant.now()).status());
    }
    @Test void writeFailureIsClassifiedNeverReportedAsSuccess() throws Exception {
        var source = mock(ValidatingDataSource.class);
        var failure = new IllegalStateException("x");
        failure.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(failure);
        var repo = new AttendanceJdbcRepository(source, Clock.systemUTC());
        assertEquals(Status.ROLLED_BACK, repo.change(admin, delete, Instant.now(), null, guard).status());
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new IllegalStateException("unclassified"));
        assertEquals(Status.COMMIT_UNKNOWN, repo.change(admin, delete, Instant.now(), null, guard).status());
    }
}
