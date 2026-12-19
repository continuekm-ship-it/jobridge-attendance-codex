package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.function.Function;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceQueryCondition;
import jp.jobridge.attendance.service.ReportCriteria;
import org.junit.jupiter.api.Test;

/** DB-free: the read-model catalog is SELECT-only and bulk (no per-user SQL), and the repositories refuse before touching a connection. */
class ReadModelJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(ch -> ch == '?').count(); }
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final LocalDate day = LocalDate.of(2026, 12, 1);

    @Test void everyTemplateHasExactlyOneRulePerPlaceholder() {
        ReadModelJdbcSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void onlySelectNoLocksNoWildcards() {
        ReadModelJdbcSql.templates().keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertTrue(s.startsWith("SELECT "), sql);
            assertFalse(s.contains("FOR UPDATE") || s.contains("LOCK IN SHARE MODE") || s.contains("SELECT *"), sql);
            assertFalse(s.contains("LIMIT") || s.contains("OFFSET"), sql);   // paging is applied after the Java filters, never in SQL
        });
    }
    @Test void everyStatementIsOneOfTheTwoFixedShapes() {
        // all users / the single requested user: exactly the two variants of each bulk statement plus the staff check
        assertEquals(1 + 7 * 2, ReadModelJdbcSql.templates().size());
        assertTrue(ReadModelJdbcSql.incompleteCount(false).contains("actual_end_at_epoch_s IS NULL") && ReadModelJdbcSql.incompleteCount(false).contains("is_deleted = 0"));
    }
    @Test void applicationCatalogStaysEmpty() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
    }
    @Test void parameterRulesRejectBadValues() {
        var r = ReadModelJdbcSql.templates().get(ReadModelJdbcSql.range(true));
        assertFalse(r.get(0).condition().test("2026-1-1"));
        assertFalse(r.get(0).condition().test("x'; DROP TABLE users;--"));
        assertTrue(r.get(0).condition().test("2026-12-01"));
        assertFalse(r.get(2).condition().test(0L));
    }
    @Test void refusesBeforeAnyConnectionOnBadArguments() {
        var source = mock(ValidatingDataSource.class);
        var q = new AttendanceQueryJdbcRepository(source);
        var r = new ReportJdbcRepository(source);
        var cond = AttendanceQueryCondition.day(day, 1);
        assertEquals(Status.INTERNAL_ERROR, q.search(null, cond, day, Instant.now(), c -> { }));
        assertEquals(Status.INTERNAL_ERROR, q.search(admin, null, day, Instant.now(), c -> { }));
        assertEquals(Status.INTERNAL_ERROR, q.search(admin, cond, day, Instant.now(), null));
        assertEquals(Status.INTERNAL_ERROR, q.dashboard(admin, null, Instant.now(), c -> { }).status());
        assertEquals(Status.INTERNAL_ERROR, r.read(null, new ReportCriteria(day, day, null), day, Instant.now()).status());
        assertEquals(Status.INTERNAL_ERROR, r.read(admin, null, day, Instant.now()).status());
        verifyNoInteractions(source);
    }
    @Test void readFailureIsUnavailableAndNothingIsDelivered() throws Exception {
        var source = mock(ValidatingDataSource.class);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new SQLException("x"));
        var delivered = new ArrayList<Object>();
        assertEquals(Status.UNAVAILABLE, new AttendanceQueryJdbcRepository(source).search(admin, AttendanceQueryCondition.day(day, 1), day, Instant.now(), delivered::add));
        assertEquals(Status.UNAVAILABLE, new AttendanceQueryJdbcRepository(source).dashboard(admin, day, Instant.now(), delivered::add).status());
        var report = new ReportJdbcRepository(source).read(admin, new ReportCriteria(day, day, null), day, Instant.now());
        assertEquals(Status.UNAVAILABLE, report.status());
        assertTrue(report.users().isEmpty() && delivered.isEmpty());
    }
}
