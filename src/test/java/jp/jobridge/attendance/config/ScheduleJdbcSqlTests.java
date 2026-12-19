package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.ScheduleRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;
import org.junit.jupiter.api.Test;

/** DB-free: the schedule SQL catalog is closed (attendance is never written) and the repository refuses before touching a connection. */
class ScheduleJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(ch -> ch == '?').count(); }
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final Command cmd = new Command(Kind.BASE, 1, 0, 0, LocalDate.of(2030, 1, 7), new Times(LocalTime.of(9, 0), LocalTime.of(17, 0)), CopyMode.NONE);
    private final ScheduleRepository.WriteGuard guard = (s, t) -> ScheduleRepository.Gate.reject(Status.DENIED);

    @Test void everyTemplateHasExactlyOneRulePerPlaceholder() {
        ScheduleJdbcSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void attendanceHistoryAndUsersAreNeverWritten() {
        ScheduleJdbcSql.templates().keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertFalse(s.contains("SELECT *"), sql);
            if (!s.startsWith("SELECT")) assertTrue(s.startsWith("INSERT INTO USER_SCHEDULES ") || s.startsWith("INSERT INTO DAILY_SCHEDULES ")
                    || s.startsWith("UPDATE USER_SCHEDULES SET ") || s.startsWith("UPDATE DAILY_SCHEDULES SET ") || s.startsWith("INSERT INTO OPERATION_LOGS "), sql);
            if (s.startsWith("UPDATE")) assertTrue(s.contains(" WHERE ID = ? AND USER_ID = ? AND VERSION = ?"), sql);
            assertFalse(s.startsWith("DELETE") || s.contains("DELETE FROM"), sql);
        });
    }
    @Test void sharedLockOnlyOnAttendanceAndForUpdateOnlyOnTheOwnRows() {
        assertTrue(ScheduleJdbcSql.ATTENDANCE_LOCK.endsWith("LOCK IN SHARE MODE"));
        assertFalse(ScheduleJdbcSql.ATTENDANCE_LOCK.contains("FOR UPDATE"));
        assertTrue(ScheduleJdbcSql.BASES_LOCK.endsWith("FOR UPDATE") && ScheduleJdbcSql.DAILIES_LOCK.endsWith("FOR UPDATE"));
    }
    @Test void applicationCatalogStaysEmpty() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
    }
    @Test void parameterRulesRejectBadValues() {
        var ins = ScheduleJdbcSql.templates().get(ScheduleJdbcSql.insert(true, true, true));
        assertFalse(ins.get(1).condition().test("2030-1-7"));
        assertFalse(ins.get(2).condition().test("24:00:00"));
        assertFalse(ins.get(2).condition().test("09:00:30"));
        assertTrue(ins.get(2).condition().test("09:00:00"));
        var audit = ScheduleJdbcSql.templates().get(ScheduleJdbcSql.AUDIT_SUCCESS);
        assertFalse(audit.get(2).condition().test("USER_CREATE"));
        assertFalse(audit.get(4).condition().test("x'; DROP TABLE users;--"));
        assertTrue(audit.get(4).condition().test("kind=BASE date=2030-01-07 before=-/- after=09:00/17:00"));
    }
    @Test void refusesBeforeAnyConnectionOnBadArguments() {
        var source = mock(ValidatingDataSource.class);
        var repo = new ScheduleJdbcRepository(source, Clock.systemUTC());
        Instant now = Instant.now();
        assertEquals(Status.NOT_STARTED, repo.change(null, cmd, now, null, guard).status());
        assertEquals(Status.NOT_STARTED, repo.change(admin, null, now, null, guard).status());
        assertEquals(Status.NOT_STARTED, repo.change(admin, cmd, null, null, guard).status());
        assertEquals(Status.NOT_STARTED, repo.change(admin, cmd, now, null, null).status());
        assertEquals(Status.DENIED, repo.read(admin, 0, now).status());
        verifyNoInteractions(source);
    }
    @Test void readFailureIsUnavailableNeverAnEmptySchedule() throws Exception {
        var source = mock(ValidatingDataSource.class);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new SQLException("x"));
        var read = new ScheduleJdbcRepository(source, Clock.systemUTC()).read(admin, 1, Instant.now());
        assertEquals(Status.UNAVAILABLE, read.status());
        assertNull(read.snapshot());
    }
    @Test void writeFailureIsClassifiedNeverReportedAsSuccess() throws Exception {
        var source = mock(ValidatingDataSource.class);
        var failure = new IllegalStateException("x");
        failure.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(failure);
        var repo = new ScheduleJdbcRepository(source, Clock.systemUTC());
        assertEquals(Status.ROLLED_BACK, repo.change(admin, cmd, Instant.now(), null, guard).status());
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new IllegalStateException("unclassified"));
        assertEquals(Status.COMMIT_UNKNOWN, repo.change(admin, cmd, Instant.now(), null, guard).status());
    }
}
