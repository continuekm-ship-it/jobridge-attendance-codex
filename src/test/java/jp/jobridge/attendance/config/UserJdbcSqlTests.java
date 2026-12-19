package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.dto.UserManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Operation;
import jp.jobridge.attendance.service.UserChangePolicy.Input;
import org.junit.jupiter.api.Test;

/** DB-free: the user SQL catalog is well formed and closed, and the repository refuses before touching a connection. */
class UserJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(ch -> ch == '?').count(); }

    @Test void everyTemplateHasExactlyOneRulePerPlaceholder() {
        UserJdbcSql.templates().forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql));
    }
    @Test void noWildcardColumnsNoDeleteNoDdlAndNoGeneratedColumnWrites() {
        UserJdbcSql.templates().keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertFalse(s.contains("SELECT *"), sql);
            assertFalse(s.startsWith("DELETE") || s.startsWith("DROP") || s.startsWith("ALTER") || s.startsWith("TRUNCATE") || s.startsWith("CREATE"), sql);
            assertFalse(s.contains("ACTIVE_SLOT"), sql);
            assertFalse(s.contains(" PASSWORD"), sql);
            if (s.startsWith("UPDATE")) assertTrue(s.contains(" WHERE "), sql);
        });
    }
    @Test void writesTouchOnlyUsersHistoryQrRevocationAndOperationLog() {
        UserJdbcSql.templates().keySet().stream().filter(s -> !s.startsWith("SELECT")).forEach(sql ->
                assertTrue(sql.startsWith("INSERT INTO users ") || sql.startsWith("UPDATE users SET ") || sql.startsWith("INSERT INTO user_status_history ")
                        || sql.startsWith("UPDATE qr_credentials SET revoked_at_epoch_ms") || sql.startsWith("INSERT INTO operation_logs "), sql));
    }
    @Test void applicationCatalogStaysEmpty() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
    }
    @Test void parameterRulesRejectBadValues() {
        var rules = UserJdbcSql.templates();
        var insert = rules.get(UserJdbcSql.insert(true, true));
        assertFalse(insert.get(0).condition().test(""));
        assertFalse(insert.get(0).condition().test("x".repeat(101)));
        assertTrue(insert.get(0).condition().test("架空一郎"));
        assertFalse(insert.get(2).condition().test("2026-4-1"));
        assertFalse(insert.get(4).condition().test("DELETED"));
        assertFalse(insert.get(5).condition().test(-1L));
        var audit = rules.get(UserJdbcSql.AUDIT_SUCCESS);
        assertFalse(audit.get(2).condition().test("STAFF_CREATE"));
        assertFalse(audit.get(3).condition().test("0"));
        assertTrue(audit.get(2).condition().test("USER_QR_REVOKE_ON_STATUS"));
    }
    @Test void nullableColumnsUseSeparateVariantsSoNoNullIsBound() {
        assertEquals(4, java.util.stream.Stream.of(false, true).flatMap(k -> java.util.stream.Stream.of(false, true).map(e -> UserJdbcSql.insert(k, e))).distinct().count());
        assertTrue(UserJdbcSql.update(false, false).contains("name_kana = NULL") && UserJdbcSql.update(false, false).contains("enrollment_end_date = NULL"));
        assertEquals(placeholders(UserJdbcSql.update(true, true)), UserJdbcSql.templates().get(UserJdbcSql.update(true, true)).size());
    }

    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private Binding create() {
        return new Binding(Operation.CREATE, 0, 0, new Input("架空一郎", null, java.time.LocalDate.of(2026, 4, 1), null, UserStatus.ACTIVE), null, Set.of());
    }
    @Test void refusesBeforeAnyConnectionOnBadArguments() throws Exception {
        var source = mock(ValidatingDataSource.class);
        var repo = new UserJdbcRepository(source, Clock.systemUTC());
        Instant now = Instant.now();
        assertEquals(Status.NOT_STARTED, repo.change(null, create(), now, null).status());
        assertEquals(Status.NOT_STARTED, repo.change(admin, null, now, null).status());
        assertEquals(Status.NOT_STARTED, repo.change(admin, create(), null, null).status());
        assertEquals(Status.DENIED, repo.search(null, new UserRepository.SearchCriteria(null, null, 1), now).status());
        assertEquals(Status.DENIED, repo.detail(admin, 0, now).status());
        assertEquals(Status.DENIED, repo.preview(admin, null, now).status());
        verifyNoInteractions(source);
    }
    @Test void readFailureIsUnavailableNotEmpty() throws Exception {
        var source = mock(ValidatingDataSource.class);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new SQLException("x"));
        var repo = new UserJdbcRepository(source, Clock.systemUTC());
        assertEquals(Status.UNAVAILABLE, repo.search(admin, new UserRepository.SearchCriteria(null, null, 1), Instant.now()).status());
        assertEquals(Status.UNAVAILABLE, repo.detail(admin, 1, Instant.now()).status());
    }
    @Test void writeFailureIsClassifiedNeverReportedAsSuccess() throws Exception {
        var source = mock(ValidatingDataSource.class);
        var failure = new IllegalStateException("x");
        failure.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(failure);
        var repo = new UserJdbcRepository(source, Clock.systemUTC());
        assertEquals(Status.ROLLED_BACK, repo.change(admin, create(), Instant.now(), null).status());
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenThrow(new IllegalStateException("unclassified"));
        assertEquals(Status.COMMIT_UNKNOWN, repo.change(admin, create(), Instant.now(), null).status());
    }
}
