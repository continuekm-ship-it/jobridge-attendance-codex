package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Reason;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.PasswordChangeService;
import jp.jobridge.attendance.service.SessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Repository decisions on mock JDBC. Actual Spring TX and MariaDB behavior require separate evidence. */
class StaffJdbcRepositoryTests {
    private static final Instant NOW = Instant.parse("2026-12-14T00:00:00Z");
    private static final long MS = NOW.toEpochMilli();
    private static final String HASH = "$argon2id$v=19$m=19456,t=2,p=1$"
            + "AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final ValidatingDataSource source = mock(ValidatingDataSource.class);
    private final Connection connection = mock(Connection.class);
    private StaffJdbcRepository repository;

    @BeforeEach void setup() throws Exception {
        repository = new StaffJdbcRepository(source, clock);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any()))
                .thenAnswer(invocation -> {
                    Function<Connection, Object> work = invocation.getArgument(1);
                    try { return work.apply(connection); }
                    catch (RuntimeException failure) {
                        // Synthetic TX outcome only; the existing data-source tests exercise the actual manager.
                        failure.addSuppressed(new ValidatingDataSource.TransactionFailure(
                                ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
                        throw failure;
                    }
                });
    }

    private ResultSet account(String sql, int count, Long until, boolean active, long auth, long version) throws SQLException {
        var ps = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(sql)).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong("id")).thenReturn(7L);
        when(rs.getString("login_id")).thenReturn("synthetic_7");
        when(rs.getString("name")).thenReturn("Synthetic");
        when(rs.getString("password_hash")).thenReturn(HASH);
        when(rs.getString("role")).thenReturn("ADMIN");
        when(rs.getInt("is_active")).thenReturn(active ? 1 : 0);
        when(rs.getInt("must_change_password")).thenReturn(1);
        when(rs.getInt("failed_login_count")).thenReturn(count);
        when(rs.getLong("auth_version")).thenReturn(auth);
        when(rs.getLong("version")).thenReturn(version);
        when(rs.getLong("created_at_epoch_ms")).thenReturn(MS - 10000);
        when(rs.getLong("updated_at_epoch_ms")).thenReturn(MS - 1000);
        // Model JDBC wasNull for each getter, particularly the nullable lock time.
        final boolean[] lastNull = {false};
        when(rs.getLong("locked_until_epoch_ms")).thenAnswer(call -> {
            lastNull[0] = until == null;
            return until == null ? 0L : until;
        });
        when(rs.wasNull()).thenAnswer(call -> {
            boolean value = lastNull[0]; lastNull[0] = false; return value;
        });
        return rs;
    }
    private PreparedStatement write(String sql) throws SQLException {
        var ps = mock(PreparedStatement.class);
        when(connection.prepareStatement(sql)).thenReturn(ps);
        when(ps.executeUpdate()).thenReturn(1);
        return ps;
    }
    private void assertOneTx() throws SQLException { verify(source).inTransaction(eq(5), any()); }

    @Test void readsAccountAndRejectsMalformedRow() throws Exception {
        account(StaffJdbcSql.BY_LOGIN, 0, null, true, 2, 3);
        var a = repository.findByLoginId("synthetic_7").orElseThrow();
        assertEquals(7, a.id()); assertEquals(2, a.authVersion()); assertNull(a.lockedUntilEpochMs());
        assertEquals(StaffRole.ADMIN, a.role());
        ResultSet invalid = account(StaffJdbcSql.BY_ID, 0, null, true, 2, 3);
        when(invalid.getInt("is_active")).thenReturn(2);
        var failure = assertThrows(IllegalStateException.class, () -> repository.findById(7));
        assertEquals("STAFF_JDBC_OPERATION_REJECTED", failure.getMessage());
    }

    @Test void rejectsInvalidLoginBeforeAnyTransaction() {
        assertThrows(IllegalStateException.class, () -> repository.findByLoginId("Synthetic "));
        assertThrows(IllegalStateException.class, () -> repository.findById(0));
        verifyNoInteractions(source, connection);
    }

    @Test void summaryReadsOnlyPublicColumns() throws Exception {
        var ps = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        when(connection.prepareStatement(StaffJdbcSql.SUMMARIES)).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong("id")).thenReturn(7L);
        when(rs.getLong("version")).thenReturn(3L);
        when(rs.getString("login_id")).thenReturn("synthetic_7");
        when(rs.getString("name")).thenReturn("Synthetic");
        when(rs.getString("role")).thenReturn("STAFF");
        when(rs.getInt("is_active")).thenReturn(0);
        var summaries = repository.findAllSummaries();
        assertEquals(1, summaries.size()); assertFalse(summaries.get(0).active());
        verify(rs, never()).getString("password_hash");
    }

    @Test void a01MatchedLoginWritesThenAuditsAndReturnsNonSecretPrincipal() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 2, null, true, 2, 3);
        var state = write(StaffJdbcSql.CLEAR_FAILURES);
        var audit = write(StaffJdbcSql.AUDIT_SUCCESS);
        var result = repository.completeLogin(7, 2, true, NOW);
        assertEquals(Outcome.SUCCESS, result.outcome());
        assertEquals(new StaffPrincipal(7, StaffRole.ADMIN, 2, true), result.principal());
        verify(state).setLong(2, 7); verify(state).setLong(3, 3); verify(state).setLong(4, 2);
        var order = inOrder(state, audit); order.verify(state).executeUpdate(); order.verify(audit).executeUpdate();
        assertOneTx();
    }

    @Test void a02MismatchUsesLatestCounterAndVersion() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 3, null, true, 2, 8);
        var state = write(StaffJdbcSql.FAILURE);
        write(StaffJdbcSql.AUDIT_DENIAL);
        var result = repository.completeLogin(7, 2, false, NOW);
        assertEquals(Outcome.DENIED, result.outcome()); assertNull(result.principal());
        verify(state).setInt(1, 4); verify(state).setLong(4, 8); verify(state).setLong(5, 2);
        assertOneTx();
    }

    @Test void a03FifthFailureLocksAndAlreadyLockedDoesNotExtend() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 4, null, true, 2, 8);
        var state = write(StaffJdbcSql.LOCK);
        write(StaffJdbcSql.AUDIT_DENIAL);
        assertEquals(Outcome.DENIED, repository.completeLogin(7, 2, false, NOW).outcome());
        verify(state).setLong(1, MS + 300000);
        account(StaffJdbcSql.LOCK_BY_ID, 5, MS + 300000, true, 2, 9);
        assertEquals(Outcome.DENIED, repository.completeLogin(7, 2, true, NOW).outcome());
        verify(state, times(1)).executeUpdate();
        verify(connection, never()).prepareStatement(StaffJdbcSql.CLEAR_FAILURES);
    }

    @Test void a04ExpiredLockRestartsCounterAtOne() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 5, MS, true, 2, 8);
        var state = write(StaffJdbcSql.FAILURE);
        write(StaffJdbcSql.AUDIT_DENIAL);
        assertEquals(Outcome.DENIED, repository.completeLogin(7, 2, false, NOW).outcome());
        verify(state).setInt(1, 1);
    }

    @Test void a07ChangedAuthenticationVersionPreventsWriteAndPrincipal() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 0, null, true, 3, 8);
        var audit = write(StaffJdbcSql.AUDIT_DENIAL);
        var result = repository.completeLogin(7, 2, true, NOW);
        assertEquals(Outcome.CONFLICT, result.outcome()); assertNull(result.principal());
        verify(audit).setString(4, "CONFLICT");
        verify(connection, never()).prepareStatement(StaffJdbcSql.CLEAR_FAILURES);
    }

    @Test void a08AuditFailureIsNotReportedAsSuccess() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 2, null, true, 2, 3);
        var state = write(StaffJdbcSql.CLEAR_FAILURES);
        var audit = write(StaffJdbcSql.AUDIT_SUCCESS);
        when(audit.executeUpdate()).thenThrow(new SQLException("synthetic private driver detail"));
        var result = repository.completeLogin(7, 2, true, NOW);
        assertEquals(Outcome.ROLLED_BACK, result.outcome()); assertNull(result.principal());
        verify(state).executeUpdate(); verify(audit).executeUpdate(); assertOneTx();
    }

    @Test void unknownSubjectHasNoStaffActorOrRawIdentifier() throws Exception {
        var audit = write(StaffJdbcSql.AUDIT_UNKNOWN);
        assertEquals(Outcome.DENIED, repository.recordDeniedAttempt(Reason.UNKNOWN_LOGIN, null, NOW));
        verify(audit).setLong(1, MS); verify(audit).executeUpdate(); verify(audit).close();
        verifyNoMoreInteractions(audit);
        assertEquals(Outcome.NOT_STARTED, repository.recordDeniedAttempt(Reason.UNKNOWN_LOGIN, 7L, NOW));
        assertOneTx();
    }

    @Test void c01c04PasswordUsesBothVersionsAndAudit() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 2, null, true, 2, 8);
        var state = write(StaffJdbcSql.PASSWORD);
        var audit = write(StaffJdbcSql.AUDIT_SUCCESS);
        assertEquals(Outcome.SUCCESS, repository.changeOwnPassword(7, 2, HASH, NOW));
        verify(state).setString(1, HASH); verify(state).setLong(4, 8); verify(state).setLong(5, 2);
        assertTrue(StaffJdbcSql.PASSWORD.contains("auth_version = auth_version + 1"));
        verify(audit).setString(3, "PASSWORD_CHANGE"); assertOneTx();
    }

    @Test void c02PasswordMismatchUsesSharedLockPolicy() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 4, null, true, 2, 8);
        var state = write(StaffJdbcSql.LOCK);
        write(StaffJdbcSql.AUDIT_PASSWORD_MISMATCH);
        assertEquals(Outcome.DENIED, repository.recordPasswordMismatch(7, 2, NOW));
        verify(state).setLong(1, MS + 300000);
    }

    @Test void a09ClassifiesTransactionEvidenceAndNeverRetries() throws Exception {
        assertEquals(Outcome.NOT_STARTED, StaffJdbcRepository.classify(new ValidatingDataSource.TransactionNotStarted(false)));
        assertEquals(Outcome.COMMIT_UNKNOWN, StaffJdbcRepository.classify(new IllegalStateException()));
        for (var entry : java.util.Map.of(
                ValidatingDataSource.Outcome.ROLLED_BACK, Outcome.ROLLED_BACK,
                ValidatingDataSource.Outcome.COMMITTED, Outcome.COMMITTED_UNSAFE,
                ValidatingDataSource.Outcome.UNKNOWN, Outcome.COMMIT_UNKNOWN).entrySet()) {
            var tx = new ValidatingDataSource.TransactionFailure(entry.getKey(), Set.of());
            assertEquals(entry.getValue(), StaffJdbcRepository.classify(tx));
            var outer = new IllegalStateException(); outer.addSuppressed(tx);
            assertEquals(entry.getValue(), StaffJdbcRepository.classify(outer));
        }
        doThrow(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.COMMITTED,
                Set.of(ValidatingDataSource.Infrastructure.RETURN_FAILED)))
                .when(source).inTransaction(eq(5), any());
        var result = repository.completeLogin(7, 2, true, NOW);
        assertEquals(Outcome.COMMITTED_UNSAFE, result.outcome()); assertNull(result.principal());
        assertOneTx(); verifyNoInteractions(connection);
    }

    @Test void s05s07VersionChangeCannotResurrectSession() throws Exception {
        var principal = new StaffPrincipal(7, StaffRole.ADMIN, 2, true);
        var service = new SessionService(repository, clock);
        var handle = service.open(principal);
        account(StaffJdbcSql.BY_ID, 0, null, true, 2, 3);
        assertNotNull(service.validate(handle, principal, false));
        account(StaffJdbcSql.BY_ID, 0, null, true, 3, 4);
        assertNull(service.validate(handle, principal, false));
        account(StaffJdbcSql.BY_ID, 0, null, true, 2, 3);
        assertNull(service.validate(handle, principal, false));
    }

    @Test void s08ReadFailureInvalidatesSession() throws Exception {
        var principal = new StaffPrincipal(7, StaffRole.ADMIN, 2, true);
        var service = new SessionService(repository, clock);
        var handle = service.open(principal);
        account(StaffJdbcSql.BY_ID, 0, null, true, 2, 3);
        assertNotNull(service.validate(handle, principal, false));
        doThrow(new ValidatingDataSource.TransactionNotStarted(false)).when(source).inTransaction(eq(5), any());
        assertNull(service.validate(handle, principal, false));
        assertNull(service.validate(handle, principal, false));
        verify(source, times(2)).inTransaction(eq(5), any());
    }

    @Test void c06UncertainWriteIsNotRetried() throws Exception {
        doThrow(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.UNKNOWN,
                Set.of(ValidatingDataSource.Infrastructure.END_UNCONFIRMED)))
                .when(source).inTransaction(eq(5), any());
        assertEquals(Outcome.COMMIT_UNKNOWN, repository.changeOwnPassword(7, 2, HASH, NOW));
        assertOneTx(); verifyNoInteractions(connection);
    }

    @Test void c06PasswordServiceUsesExistingUnsafeExternalStatus() throws Exception {
        account(StaffJdbcSql.BY_ID, 0, null, true, 2, 3);
        var staff = repository.findById(7).orElseThrow();
        var reads = mock(jp.jobridge.attendance.repository.StaffRepository.class);
        var state = mock(AuthenticationStateRepository.class);
        var hashes = mock(PasswordHashService.class);
        when(reads.findById(7)).thenReturn(Optional.of(staff));
        when(hashes.isSupportedHash(HASH)).thenReturn(true);
        String old = "synthetic-old-password", next = "synthetic-new-password";
        when(hashes.matches(old, HASH)).thenReturn(true);
        when(hashes.encode(next)).thenReturn(HASH);
        when(state.changeOwnPassword(7, 2, HASH, NOW)).thenReturn(Outcome.COMMITTED_UNSAFE, Outcome.NOT_STARTED);
        var service = new PasswordChangeService(reads, state, hashes, new AuthenticationAdmissionControl(), clock);
        var principal = new StaffPrincipal(7, StaffRole.ADMIN, 2, true);
        assertEquals(Status.COMMIT_UNKNOWN, service.change(principal, old, next, next));
        assertEquals(Status.INTERNAL_ERROR, service.change(principal, old, next, next));
        verify(state, times(2)).changeOwnPassword(7, 2, HASH, NOW);
    }
    @Test void loginAuditBindsOnlyTheSuppliedNumericAddress() throws Exception {
        account(StaffJdbcSql.LOCK_BY_ID, 0, null, true, 2, 3);
        write(StaffJdbcSql.CLEAR_FAILURES);
        var audit = write(StaffJdbcSql.withAddress(StaffJdbcSql.AUDIT_SUCCESS));
        assertEquals(Outcome.SUCCESS, repository.completeLogin(7, 2, true, NOW, "192.0.2.8").outcome());
        verify(audit).setString(5, "192.0.2.8");
        verify(audit).executeUpdate(); assertOneTx();
    }
    @Test void invalidAddressFallsBackToLiteralNullWithoutRawInput() throws Exception {
        var audit = write(StaffJdbcSql.AUDIT_UNKNOWN);
        assertEquals(Outcome.DENIED, repository.recordDeniedAttempt(Reason.UNKNOWN_LOGIN, null, NOW, "forged.example"));
        verify(audit).setLong(1, MS); verify(audit).executeUpdate(); verify(audit).close();
        verifyNoMoreInteractions(audit);
        verify(connection, never()).prepareStatement(StaffJdbcSql.withAddress(StaffJdbcSql.AUDIT_UNKNOWN));
        assertOneTx();
    }
    @Test void passwordPrecheckDenialDoesNotChangeCountersAndUsesPasswordOperation() throws Exception {
        var audit = write(StaffJdbcSql.withAddress(StaffJdbcSql.AUDIT_DENIAL));
        assertEquals(Outcome.DENIED, repository.recordPasswordDeniedAttempt(Reason.LOCKED, 7, NOW, "2001:db8::1"));
        verify(audit).setString(2, "PASSWORD_CHANGE"); verify(audit).setString(4, "LOCKED");
        verify(audit).setString(5, "2001:db8::1"); verify(audit).executeUpdate();
        verify(connection).prepareStatement(StaffJdbcSql.withAddress(StaffJdbcSql.AUDIT_DENIAL));
        verifyNoMoreInteractions(connection); assertOneTx();
    }
    @Test void admissionSnapshotWritesOnlyNonzeroReasonCountsInOneTx() throws Exception {
        var rate = write(StaffJdbcSql.AUDIT_ADMISSION_RATE);
        var busy = write(StaffJdbcSql.AUDIT_ADMISSION_BUSY);
        assertEquals(Outcome.SUCCESS, repository.recordAdmissionAudit(NOW, 16, 26));
        verify(rate).setString(2, "16"); verify(busy).setString(2, "26");
        verify(rate).executeUpdate(); verify(busy).executeUpdate(); assertOneTx();
    }
    @Test void admissionFailureOrUnknownNeverReplaysSnapshot() throws Exception {
        var rate = write(StaffJdbcSql.AUDIT_ADMISSION_RATE);
        var busy = write(StaffJdbcSql.AUDIT_ADMISSION_BUSY);
        when(busy.executeUpdate()).thenThrow(new SQLException("synthetic failure"));
        assertEquals(Outcome.ROLLED_BACK, repository.recordAdmissionAudit(NOW, 2, 3));
        verify(rate).executeUpdate(); verify(busy).executeUpdate(); assertOneTx();
        doThrow(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.UNKNOWN,
                Set.of())).when(source).inTransaction(eq(5), any());
        assertEquals(Outcome.COMMIT_UNKNOWN, repository.recordAdmissionAudit(NOW, 2, 3));
        verify(source, times(2)).inTransaction(eq(5), any());
        verify(rate).executeUpdate(); verify(busy).executeUpdate();
    }
    @Test void zeroCountsAndInvalidSnapshotDoNotStartTransactions() throws Exception {
        assertEquals(Outcome.NOT_STARTED, repository.recordAdmissionAudit(NOW, 0, 0));
        assertEquals(Outcome.NOT_STARTED, repository.recordAdmissionAudit(NOW, -1, 1));
        verifyNoInteractions(source, connection);
        var busy = write(StaffJdbcSql.AUDIT_ADMISSION_BUSY);
        assertEquals(Outcome.SUCCESS, repository.recordAdmissionAudit(NOW, 0, 4));
        verify(busy).setString(2, "4");
        verify(connection, never()).prepareStatement(StaffJdbcSql.AUDIT_ADMISSION_RATE); assertOneTx();
    }
}
