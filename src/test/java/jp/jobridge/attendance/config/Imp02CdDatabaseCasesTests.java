package jp.jobridge.attendance.config;

import static jp.jobridge.attendance.config.Imp02CdDatabaseCases.Subject.*;
import static jp.jobridge.attendance.dto.StaffManagementResult.Status.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import jp.jobridge.attendance.config.Imp02CdDatabaseCases.Fixture;
import jp.jobridge.attendance.config.Imp02CdDatabaseCases.ScenarioClock;
import jp.jobridge.attendance.config.Imp02CdDatabaseCases.Subject;
import jp.jobridge.attendance.config.Imp02CdDatabaseEntryTests.Jdbc;
import jp.jobridge.attendance.dto.AuthenticationResult;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.StaffManagementPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Scripted JDBC snapshots exercise the actual service, repository, and transaction code. */
@Timeout(20)
class Imp02CdDatabaseCasesTests {
    private static final Instant START = Instant.parse("2026-12-14T00:00:00Z");
    private static final String OLD = "Synthetic initial password";
    private static final String NEW = "Synthetic replacement password";
    private static final String WRONG = "Synthetic incorrect password";
    private static final PasswordHashService HASHES = new PasswordHashService();
    private static final String OLD_HASH = HASHES.encode(OLD);
    private static final Fixture FIXTURE = new Fixture("unit", Map.of(ADMIN, 101L, PEER, 102L, WORKER, 103L, CREATED, 104L));
    private static final AuthenticationResult.Status AUTH_OK = AuthenticationResult.Status.SUCCESS;
    private static final AuthenticationResult.Status AUTH_DENIED = AuthenticationResult.Status.AUTH_FAILED;
    private static final StaffPrincipal OPERATOR = new StaffPrincipal(FIXTURE.id(ADMIN), StaffRole.ADMIN, 1, false);
    private static final StaffPrincipal OTHER_ADMIN = new StaffPrincipal(FIXTURE.id(PEER), StaffRole.ADMIN, 1, false);
    private static final StaffPrincipal WORKER_PRINCIPAL = new StaffPrincipal(FIXTURE.id(WORKER), StaffRole.STAFF, 1, false);

    @Test
    void registeredFixtureUsesTheReturnedIdAndRejectsForeignRowsBeforeJdbc() throws Exception {
        var fixture = new Fixture("ready9", Map.of());
        var accepted = new Imp02CdDatabaseVerification.Staff(804, "cd-ready9-worker", "Worker", StaffRole.STAFF,
                true, false, 0, null, 1, 2);
        fixture.register(WORKER, accepted);
        assertEquals(804, fixture.id(WORKER));
        assertThrows(IllegalStateException.class, () -> fixture.register(PEER, accepted));
        var verification = mock(Imp02CdDatabaseVerification.class);
        var wrongId = new Imp02CdDatabaseVerification.Staff(999, accepted.login(), accepted.name(), accepted.role(),
                true, false, 0, null, 1, 2);
        when(verification.find(accepted.login())).thenReturn(java.util.Optional.of(wrongId));
        var jdbc = new Jdbc();
        try (var run = new Imp02CdDatabaseCases(jdbc.driver, "fixture", fixture, new ScenarioClock(START), HASHES, verification)) {
            assertThrows(IllegalStateException.class, () -> run.login(WORKER, OLD, AUTH_OK));
            assertThrows(IllegalStateException.class, () -> run.login(WORKER, OLD, AUTH_OK));
        }
        verifyNoInteractions(jdbc.driver);
    }

    @Test void firstBootstrapWinnerKeepsPeerAvailable() throws Exception { checkBootstrapWinner(false); }

    @Test void alternateBootstrapWinnerKeepsPeerAvailable() throws Exception { checkBootstrapWinner(true); }

    private void checkBootstrapWinner(boolean alternate) throws Exception {
        var fixture = new Fixture("branch", Map.of());
        var jdbc = new Jdbc();
        when(jdbc.fixture.rows.getString(4)).thenReturn("jobridge_cd_it_verify@localhost");
        String first = fixture.login(ADMIN), other = fixture.bootstrapAlternateLogin(), peer = fixture.login(PEER);
        assertEquals(3, java.util.Set.of(first, other, peer).size());
        String winner = alternate ? other : first;
        var lookup = mock(PreparedStatement.class);
        var bound = new AtomicReference<String>();
        when(jdbc.fixture.connection.prepareStatement(DatabaseConnectionFactory.CD_VERIFY_STAFF)).thenReturn(lookup);
        doAnswer(call -> { bound.set(call.getArgument(1)); return null; }).when(lookup).setString(eq(1), anyString());
        when(lookup.executeQuery()).thenAnswer(call -> {
            var row = mock(ResultSet.class);
            if (winner.equals(bound.get())) {
                when(row.next()).thenReturn(true, false);
                when(row.getLong(1)).thenReturn(801L);
                when(row.getString(2)).thenReturn(winner);
                when(row.getString(3)).thenReturn("C/D Fixture Administrator");
                when(row.getString(4)).thenReturn("ADMIN");
                when(row.getLong(5)).thenReturn(1L);
                when(row.getLong(6)).thenReturn(1L);
                when(row.getLong(9)).thenReturn(1L);
                when(row.getLong(10)).thenReturn(1L);
                when(row.wasNull()).thenReturn(false, true, false, false, false, false, false);
            } else when(row.next()).thenReturn(false);
            return row;
        });
        try (var verification = new Imp02CdDatabaseVerification("fixture", jdbc.driver)) {
            Imp02CdDatabaseCases.acceptBootstrapWinner(fixture, verification,
                    alternate ? DENIED : SUCCESS, alternate ? SUCCESS : DENIED);
            assertTrue(verification.find(peer).isEmpty());
        }
        assertEquals(winner, fixture.login(ADMIN));
        assertEquals(801, fixture.id(ADMIN));
        assertEquals(peer, fixture.login(PEER));
        assertNotEquals(fixture.login(ADMIN), fixture.login(PEER));
        fixture.register(PEER, new Imp02CdDatabaseVerification.Staff(802, peer, "Peer", StaffRole.STAFF,
                true, true, 0, null, 1, 1));
        assertEquals(802, fixture.id(PEER));
        verify(lookup).setString(1, first);
        verify(lookup).setString(1, other);
        verify(lookup).setString(1, peer);
        assertTrue(jdbc.closed.get());
    }

    @Test
    void dedicatedAuditInjectionFailsOnlyTheSingleMatchingRenameBeforeDelegation() throws Exception {
        var jdbc = new Jdbc();
        var raw = jdbc.update(StaffManagementSql.SUCCESS);
        var fault = new Imp02CdDatabaseCases.AuditFault(jdbc.driver, FIXTURE.id(ADMIN), FIXTURE.id(WORKER));
        try (var connection = fault.driver().connect(DatabaseConnectionValidator.CD_URL, new java.util.Properties());
                var statement = connection.prepareStatement(StaffManagementSql.SUCCESS)) {
            statement.setLong(2, FIXTURE.id(ADMIN));
            statement.setString(3, "STAFF_RENAME");
            statement.setString(4, Long.toString(FIXTURE.id(PEER)));
            assertEquals(1, statement.executeUpdate());
            statement.setString(4, Long.toString(FIXTURE.id(WORKER)));
            assertThrows(SQLException.class, statement::executeUpdate);
            verify(raw).executeUpdate();
            assertTrue(fault.fired());
        }
    }

    @Test
    void successfulLoginClearsFailuresAndCommitsOneSuccessAudit() throws Exception {
        var s = new Script();
        var before = row(WORKER, StaffRole.STAFF, true, false, 2, null, 1, 3);
        s.query(StaffJdbcSql.BY_LOGIN, before);
        s.query(StaffJdbcSql.LOCK_BY_ID, before);
        var clear = s.update(StaffJdbcSql.CLEAR_FAILURES);
        var audit = s.update(StaffJdbcSql.AUDIT_SUCCESS);
        try (var run = s.open()) {
            assertEquals(WORKER_PRINCIPAL, run.login(WORKER, OLD, AUTH_OK));
        }
        verify(clear).setLong(2, FIXTURE.id(WORKER));
        verify(clear).setLong(3, 3);
        verify(audit).setString(3, "LOGIN");
        verify(audit).executeUpdate();
        verify(s.jdbc.fixture.connection, times(2)).commit(); // Read snapshot and atomic write.
        s.finished();
    }

    @Test
    void fiveBadPasswordsBindCountersAndExactlyOneFiveMinuteLock() throws Exception {
        var s = new Script();
        var failures = new PreparedStatement[4];
        var audits = new PreparedStatement[5];
        PreparedStatement lock = null;
        for (int failuresBefore = 0; failuresBefore < 5; failuresBefore++) {
            var snapshot = row(WORKER, StaffRole.STAFF, true, false, failuresBefore, null, 1, 1 + failuresBefore);
            s.query(StaffJdbcSql.BY_LOGIN, snapshot);
            s.query(StaffJdbcSql.LOCK_BY_ID, snapshot);
            if (failuresBefore < 4) failures[failuresBefore] = s.update(StaffJdbcSql.FAILURE);
            else lock = s.update(StaffJdbcSql.LOCK);
            audits[failuresBefore] = s.update(StaffJdbcSql.AUDIT_DENIAL);
        }
        try (var run = s.open()) {
            for (int attempt = 0; attempt < 5; attempt++) assertNull(run.login(WORKER, WRONG, AUTH_DENIED));
        }
        for (int index = 0; index < failures.length; index++) verify(failures[index]).setInt(1, index + 1);
        verify(lock).setLong(1, START.plusSeconds(300).toEpochMilli());
        verify(lock).setLong(3, FIXTURE.id(WORKER));
        for (var audit : audits) {
            verify(audit).setString(4, "INVALID_PASSWORD");
            verify(audit).executeUpdate();
        }
        s.finished();
    }

    @Test
    void lockedAccountDeniesBeforeDeadlineAndAuthenticatesAtDeadlineWithoutWaiting() throws Exception {
        var s = new Script();
        var deadline = START.plusSeconds(300);
        var snapshot = row(WORKER, StaffRole.STAFF, true, false, 5, deadline, 1, 6);
        s.query(StaffJdbcSql.BY_LOGIN, snapshot);
        var locked = s.update(StaffJdbcSql.AUDIT_DENIAL);
        s.query(StaffJdbcSql.BY_LOGIN, snapshot);
        s.query(StaffJdbcSql.LOCK_BY_ID, snapshot);
        var clear = s.update(StaffJdbcSql.CLEAR_FAILURES);
        var success = s.update(StaffJdbcSql.AUDIT_SUCCESS);
        try (var run = s.open()) {
            s.clock.advanceTo(deadline.minusMillis(1));
            assertNull(run.login(WORKER, OLD, AUTH_DENIED));
            s.clock.advanceTo(deadline);
            assertEquals(WORKER_PRINCIPAL, run.login(WORKER, OLD, AUTH_OK));
        }
        verify(locked).setString(4, "LOCKED");
        verify(clear).setLong(1, deadline.toEpochMilli());
        verify(success).executeUpdate();
        s.finished();
    }

    @Test
    void ownPasswordChangeRejectsOldPasswordAndInvalidatesPreviousAuthVersion() throws Exception {
        var s = new Script();
        var before = worker();
        s.query(StaffJdbcSql.BY_ID, before);
        s.query(StaffJdbcSql.BY_ID, before);
        s.query(StaffJdbcSql.LOCK_BY_ID, before);
        var update = s.update(StaffJdbcSql.PASSWORD);
        var replacement = captureHash(update, 1);
        var passwordAudit = s.update(StaffJdbcSql.AUDIT_SUCCESS);
        var after = row(WORKER, StaffRole.STAFF, true, false, 0, null, 2, 2);
        s.queryWithHash(StaffJdbcSql.BY_ID, after, replacement);
        s.queryWithHash(StaffJdbcSql.BY_LOGIN, after, replacement);
        s.queryWithHash(StaffJdbcSql.LOCK_BY_ID, after, replacement);
        s.update(StaffJdbcSql.FAILURE);
        var denial = s.update(StaffJdbcSql.AUDIT_DENIAL);
        var afterFailure = row(WORKER, StaffRole.STAFF, true, false, 1, null, 2, 3);
        s.queryWithHash(StaffJdbcSql.BY_LOGIN, afterFailure, replacement);
        s.queryWithHash(StaffJdbcSql.LOCK_BY_ID, afterFailure, replacement);
        s.update(StaffJdbcSql.CLEAR_FAILURES);
        var loginAudit = s.update(StaffJdbcSql.AUDIT_SUCCESS);
        try (var run = s.open()) {
            var oldSession = run.openSession(WORKER, WORKER_PRINCIPAL);
            assertNotNull(run.validateSession(WORKER, WORKER_PRINCIPAL, oldSession));
            run.changePassword(WORKER, WORKER_PRINCIPAL, OLD, NEW, AUTH_OK);
            assertNull(run.validateSession(WORKER, WORKER_PRINCIPAL, oldSession));
            assertNull(run.login(WORKER, OLD, AUTH_DENIED));
            assertEquals(2, run.login(WORKER, NEW, AUTH_OK).authVersion());
        }
        assertTrue(HASHES.matches(NEW, replacement.get()));
        verify(update).setLong(5, 1);
        verify(passwordAudit).setString(3, "PASSWORD_CHANGE");
        verify(denial).setString(4, "INVALID_PASSWORD");
        verify(loginAudit).setString(3, "LOGIN");
        s.finished();
    }

    @Test
    void staleAuthenticationRejectsUpdateAndCommitsConflictAuditOnly() throws Exception {
        var s = new Script();
        s.query(StaffJdbcSql.LOCK_BY_ID, row(WORKER, StaffRole.STAFF, true, false, 0, null, 2, 4));
        var audit = s.update(StaffJdbcSql.AUDIT_DENIAL);
        try (var run = s.open()) { run.staleLogin(WORKER, 1, START); }
        verify(audit).setString(4, "CONFLICT");
        verify(s.jdbc.fixture.connection, never()).prepareStatement(StaffJdbcSql.CLEAR_FAILURES);
        s.finished();
    }

    @Test
    void registrationUsesExpectedFixtureAndRejectsDuplicateEvenWhenInactive() throws Exception {
        var s = new Script();
        s.query(StaffManagementSql.LOCK_ALL, admin());
        var insert = s.update(StaffManagementSql.INSERT);
        var newHash = captureHash(insert, 3);
        var created = row(CREATED, StaffRole.STAFF, true, true, 0, null, 1, 1);
        s.queryWithHash(StaffManagementSql.LOCK_LOGIN, created, newHash);
        var success = s.update(StaffManagementSql.SUCCESS);
        s.queryWithHash(StaffJdbcSql.BY_ID, created, newHash);
        s.query(StaffManagementSql.LOCK_ALL, admin(), row(CREATED, StaffRole.STAFF, false, true, 0, null, 2, 2));
        var duplicate = s.update(StaffManagementSql.FAILURE_NO_TARGET);
        try (var run = s.open()) {
            run.create(OPERATOR, created.name, NEW, SUCCESS);
            assertTrue(run.account(CREATED).mustChangePassword());
            run.create(OPERATOR, created.name, NEW, DUPLICATE_LOGIN);
        }
        verify(insert).setString(1, FIXTURE.login(CREATED));
        verify(insert).setString(4, "STAFF");
        verify(success).setString(3, "STAFF_CREATE");
        verify(duplicate).setString(4, "DUPLICATE_LOGIN");
        verify(s.jdbc.fixture.connection).prepareStatement(StaffManagementSql.INSERT);
        s.finished();
    }

    @Test
    void renameUsesVersionRoleUsesAuthVersionAndStaleEditOnlyAudits() throws Exception {
        var s = new Script();
        s.query(StaffManagementSql.LOCK_ALL, admin(), worker());
        var rename = s.update(StaffManagementSql.RENAME);
        var renameAudit = s.update(StaffManagementSql.SUCCESS);
        var renamed = row(WORKER, StaffRole.STAFF, true, false, 0, null, 1, 2).withName("Renamed fixture");
        s.query(StaffManagementSql.LOCK_ALL, admin(), renamed);
        var staleAudit = s.update(StaffManagementSql.FAILURE);
        s.query(StaffManagementSql.LOCK_ALL, admin(), renamed);
        var role = s.update(StaffManagementSql.ROLE);
        var roleAudit = s.update(StaffManagementSql.SUCCESS);
        s.query(StaffJdbcSql.BY_ID, row(WORKER, StaffRole.ADMIN, true, false, 0, null, 2, 3).withName(renamed.name));
        try (var run = s.open()) {
            run.rename(OPERATOR, WORKER, 1, renamed.name, SUCCESS);
            run.rename(OPERATOR, WORKER, 1, "Stale edit", CONFLICT);
            run.changeRole(OPERATOR, WORKER, 2, StaffRole.ADMIN, SUCCESS);
            var after = run.account(WORKER);
            assertEquals(renamed.name, after.name());
            assertEquals(StaffRole.ADMIN, after.role());
            assertEquals(2, after.authVersion());
            assertEquals(3, after.version());
        }
        verify(rename).setLong(4, 1);
        verify(role).setLong(4, 2);
        verify(role).setLong(5, 1);
        verify(renameAudit).setString(3, "STAFF_RENAME");
        verify(staleAudit).setString(5, "CONFLICT");
        verify(roleAudit).setString(3, "STAFF_CHANGE_ROLE");
        s.finished();
    }

    @Test
    void deactivationInvalidatesSessionAndReactivationForcesPasswordChange() throws Exception {
        var s = new Script();
        s.query(StaffManagementSql.LOCK_ALL, admin(), worker());
        var deactivate = s.update(StaffManagementSql.DEACTIVATE);
        var deactivateAudit = s.update(StaffManagementSql.SUCCESS);
        var inactive = row(WORKER, StaffRole.STAFF, false, false, 0, null, 2, 2);
        s.query(StaffJdbcSql.BY_ID, inactive);
        s.query(StaffJdbcSql.BY_LOGIN, inactive);
        var inactiveAudit = s.update(StaffJdbcSql.AUDIT_DENIAL);
        s.query(StaffJdbcSql.LOCK_BY_ID, admin());
        s.query(StaffJdbcSql.LOCK_BY_ID, inactive);
        s.query(StaffManagementSql.LOCK_ALL, admin(), inactive);
        var reactivate = s.update(StaffManagementSql.REACTIVATE);
        var restoredHash = captureHash(reactivate, 1);
        var reactivateAudit = s.update(StaffManagementSql.SUCCESS);
        var active = row(WORKER, StaffRole.STAFF, true, true, 0, null, 3, 3);
        s.queryWithHash(StaffJdbcSql.BY_LOGIN, active, restoredHash);
        s.queryWithHash(StaffJdbcSql.LOCK_BY_ID, active, restoredHash);
        s.update(StaffJdbcSql.CLEAR_FAILURES);
        var loginAudit = s.update(StaffJdbcSql.AUDIT_SUCCESS);
        try (var run = s.open()) {
            var session = run.openSession(WORKER, WORKER_PRINCIPAL);
            run.deactivate(ADMIN, OPERATOR, WORKER, 1, SUCCESS);
            assertNull(run.validateSession(WORKER, WORKER_PRINCIPAL, session));
            assertNull(run.login(WORKER, OLD, AUTH_DENIED));
            run.reactivate(OPERATOR, WORKER, 2, NEW, SUCCESS);
            var principal = run.login(WORKER, NEW, AUTH_OK);
            assertEquals(3, principal.authVersion());
            assertTrue(principal.mustChangePassword());
        }
        verify(deactivate).setLong(2, FIXTURE.id(WORKER));
        verify(deactivateAudit).setString(3, "STAFF_DEACTIVATE");
        verify(inactiveAudit).setString(4, "INACTIVE");
        verify(reactivateAudit).setString(3, "STAFF_REACTIVATE");
        verify(loginAudit).executeUpdate();
        s.finished();
    }

    @Test
    void adminResetOfLockedWorkerRestoresLoginButRequiresPasswordChange() throws Exception {
        var s = new Script();
        s.query(StaffManagementSql.LOCK_ALL, admin(), row(WORKER, StaffRole.STAFF, true, false, 5,
                START.plusSeconds(300), 1, 6));
        var reset = s.update(StaffManagementSql.RESET_PASSWORD);
        var replacement = captureHash(reset, 1);
        var audit = s.update(StaffManagementSql.SUCCESS);
        var resetRow = row(WORKER, StaffRole.STAFF, true, true, 0, null, 2, 7);
        s.queryWithHash(StaffJdbcSql.BY_ID, resetRow, replacement);
        s.queryWithHash(StaffJdbcSql.BY_LOGIN, resetRow, replacement);
        s.queryWithHash(StaffJdbcSql.LOCK_BY_ID, resetRow, replacement);
        s.update(StaffJdbcSql.CLEAR_FAILURES);
        var loginAudit = s.update(StaffJdbcSql.AUDIT_SUCCESS);
        try (var run = s.open()) {
            run.reset(OPERATOR, WORKER, 6, NEW, SUCCESS);
            var state = run.account(WORKER);
            assertEquals(0, state.failedLoginCount());
            assertNull(state.lockedUntilEpochMs());
            assertTrue(run.login(WORKER, NEW, AUTH_OK).mustChangePassword());
        }
        verify(reset).setLong(4, 6);
        verify(audit).setString(3, "STAFF_RESET_PASSWORD");
        verify(loginAudit).executeUpdate();
        s.finished();
    }

    @Test
    void soleAdminCannotDeactivateOrDemoteSelfAndPolicyProtectsLastAdmin() throws Exception {
        var s = new Script();
        try (var run = s.open()) {
            run.deactivate(ADMIN, OPERATOR, ADMIN, 1, DENIED);
            run.changeRole(OPERATOR, ADMIN, 1, StaffRole.STAFF, DENIED);
        }
        var account = new StaffAccount(FIXTURE.id(ADMIN), FIXTURE.login(ADMIN), admin().name, OLD_HASH, StaffRole.ADMIN,
                true, false, 0, null, 1, 1, START.toEpochMilli(), START.toEpochMilli());
        var policy = new StaffManagementPolicy();
        assertEquals(StaffManagementPolicy.Result.LAST_ADMIN_PROTECTED, policy.canDeactivate(account, 1));
        assertEquals(StaffManagementPolicy.Result.LAST_ADMIN_PROTECTED, policy.canChangeRole(account, StaffRole.STAFF, 1));
        verifyNoInteractions(s.jdbc.driver);
        s.finished();
    }

    @Test
    void competingAdminsUseTwoLoansAndOnlyTheStillActiveActorCanCommitAnUpdate() throws Exception {
        var first = new Script();
        var second = new Script();
        when(first.jdbc.driver.connect(anyString(), any())).thenReturn(first.jdbc.fixture.connection, second.jdbc.fixture.connection);
        first.query(StaffManagementSql.LOCK_ALL, admin(), row(PEER, StaffRole.ADMIN, true, false, 0, null, 1, 1));
        var changed = first.update(StaffManagementSql.DEACTIVATE);
        var audit = first.update(StaffManagementSql.SUCCESS);
        var scan = second.add(StaffManagementSql.LOCK_ALL);
        var winnerAtAudit = new CountDownLatch(1);
        var peerAtScan = new CountDownLatch(1);
        var winnerCommitted = new CountDownLatch(1);
        when(audit.executeUpdate()).thenAnswer(call -> { winnerAtAudit.countDown(); Imp02CdDatabaseEntryTests.await(peerAtScan); return 1; });
        doAnswer(call -> { winnerCommitted.countDown(); return null; }).when(first.jdbc.fixture.connection).commit();
        when(scan.executeQuery()).thenAnswer(call -> {
            peerAtScan.countDown();
            Imp02CdDatabaseEntryTests.await(winnerCommitted);
            return rows(admin(), row(PEER, StaffRole.ADMIN, false, false, 0, null, 2, 2));
        });
        try (var run = first.open(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var winner = workers.submit(() -> run.deactivate(ADMIN, OPERATOR, PEER, 1, SUCCESS));
            Imp02CdDatabaseEntryTests.await(winnerAtAudit);
            var peer = workers.submit(() -> run.deactivate(PEER, OTHER_ADMIN, ADMIN, 1, DENIED));
            winner.get(6, TimeUnit.SECONDS);
            peer.get(6, TimeUnit.SECONDS);
        }
        verify(first.jdbc.driver, times(2)).connect(anyString(), any());
        verify(changed).setLong(2, FIXTURE.id(PEER));
        verify(audit).executeUpdate();
        verify(second.jdbc.fixture.connection, never()).prepareStatement(StaffManagementSql.DEACTIVATE);
        first.finished();
        second.finished();
        assertTrue(second.jdbc.closed.get());
    }

    @Test
    void auditFailureRollsBackBusinessWriteAndPreventsASecondOperation() throws Exception {
        var s = new Script();
        s.query(StaffManagementSql.LOCK_ALL, admin(), worker());
        var update = s.update(StaffManagementSql.RENAME);
        var audit = s.update(StaffManagementSql.SUCCESS);
        when(audit.executeUpdate()).thenThrow(new SQLException("synthetic audit fault"));
        try (var run = s.open()) {
            run.rename(OPERATOR, WORKER, 1, "Fixture rename", ROLLED_BACK);
            assertThrows(IllegalStateException.class, () -> run.rename(OPERATOR, WORKER, 1, "Fixture rename", SUCCESS));
        }
        var order = inOrder(update, audit, s.jdbc.fixture.connection);
        order.verify(update).executeUpdate();
        order.verify(audit).executeUpdate();
        order.verify(s.jdbc.fixture.connection).rollback();
        verify(s.jdbc.fixture.connection, never()).commit();
        verify(update).executeUpdate();
        verify(audit).executeUpdate();
        s.finished();
    }

    @Test
    void fixtureScopeRejectsUnknownTargetAndActorBeforeStartingJdbc() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> new Fixture("wrong label", Map.of(WORKER, 103L)));
        assertThrows(IllegalArgumentException.class, () -> new Fixture("unit", Map.of(WORKER, 103L, ADMIN, 103L)));
        var s = new Script();
        var restricted = new Fixture("unit", Map.of(ADMIN, 101L));
        try (var run = new Imp02CdDatabaseCases(s.jdbc.driver, "fixture", restricted, s.clock, HASHES)) {
            assertThrows(IllegalArgumentException.class, () -> run.rename(OPERATOR, WORKER, 1, "Fixture rename", SUCCESS));
            assertThrows(IllegalStateException.class, () -> run.login(ADMIN, OLD, AUTH_OK));
        }
        try (var run = new Imp02CdDatabaseCases(s.jdbc.driver, "fixture", restricted, s.clock, HASHES)) {
            assertThrows(IllegalStateException.class, () -> run.deactivate(ADMIN, OTHER_ADMIN, ADMIN, 1, DENIED));
            assertThrows(IllegalStateException.class, () -> run.login(ADMIN, OLD, AUTH_OK));
        }
        verifyNoInteractions(s.jdbc.driver);
        s.finished();
    }

    private static AtomicReference<String> captureHash(PreparedStatement statement, int parameter) throws SQLException {
        var captured = new AtomicReference<String>();
        doAnswer(call -> { captured.set(call.getArgument(1)); return null; }).when(statement).setString(eq(parameter), anyString());
        return captured;
    }

    private static Row admin() { return row(ADMIN, StaffRole.ADMIN, true, false, 0, null, 1, 1); }
    private static Row worker() { return row(WORKER, StaffRole.STAFF, true, false, 0, null, 1, 1); }

    private static Row row(Subject subject, StaffRole role, boolean active, boolean forced, int failed, Instant locked,
            long authVersion, long version) {
        return new Row(subject, "Fixture " + subject, role, active, forced, failed, locked, authVersion, version, OLD_HASH);
    }

    private record Row(Subject subject, String name, StaffRole role, boolean active, boolean forced, int failed,
                       Instant locked, long authVersion, long version, String hash) {
        Row withName(String next) { return new Row(subject, next, role, active, forced, failed, locked, authVersion, version, hash); }
        Row withHash(String next) { return new Row(subject, name, role, active, forced, failed, locked, authVersion, version, next); }
    }

    private static ResultSet rows(Row... data) throws SQLException {
        var result = mock(ResultSet.class);
        var cursor = new RowCursor(data);
        when(result.next()).thenAnswer(call -> ++cursor.index < data.length);
        when(result.getLong(anyString())).thenAnswer(call -> cursor.getLong(call.getArgument(0)));
        when(result.getString(anyString())).thenAnswer(call -> cursor.getString(call.getArgument(0)));
        when(result.getInt(anyString())).thenAnswer(call -> cursor.getInt(call.getArgument(0)));
        when(result.wasNull()).thenAnswer(call -> cursor.nullRead);
        return result;
    }

    private static final class RowCursor {
        private final Row[] rows;
        int index = -1;
        boolean nullRead;

        RowCursor(Row[] rows) { this.rows = rows; }

        long getLong(String column) {
            Row row = rows[index];
            nullRead = false;
            return switch (column) {
                case "id" -> FIXTURE.id(row.subject);
                case "version" -> row.version;
                case "auth_version" -> row.authVersion;
                case "created_at_epoch_ms", "updated_at_epoch_ms" -> START.toEpochMilli();
                case "locked_until_epoch_ms" -> {
                    nullRead = row.locked == null;
                    yield nullRead ? 0 : row.locked.toEpochMilli();
                }
                default -> throw new AssertionError("Unexpected numeric column");
            };
        }

        String getString(String column) {
            Row row = rows[index];
            return switch (column) {
                case "login_id" -> FIXTURE.login(row.subject);
                case "name" -> row.name;
                case "role" -> row.role.name();
                case "password_hash" -> row.hash;
                default -> throw new AssertionError("Unexpected text column");
            };
        }

        int getInt(String column) {
            Row row = rows[index];
            nullRead = false;
            return switch (column) {
                case "is_active" -> row.active ? 1 : 0;
                case "must_change_password" -> row.forced ? 1 : 0;
                case "failed_login_count" -> row.failed;
                default -> throw new AssertionError("Unexpected integer column");
            };
        }
    }

    private record Step(String sql, PreparedStatement statement) { }

    private static final class Script {
        final Jdbc jdbc = new Jdbc();
        final ScenarioClock clock = new ScenarioClock(START);
        private final ArrayDeque<Step> steps = new ArrayDeque<>();

        Script() throws SQLException {
            when(jdbc.fixture.connection.prepareStatement(anyString())).thenAnswer(call -> {
                Step step = steps.poll();
                if (step == null || !step.sql.equals(call.getArgument(0))) {
                    throw new AssertionError("Unexpected prepared operation at fixture step");
                }
                return step.statement;
            });
        }

        Imp02CdDatabaseCases open() { return new Imp02CdDatabaseCases(jdbc.driver, "fixture", FIXTURE, clock, HASHES); }

        PreparedStatement add(String sql) {
            var statement = mock(PreparedStatement.class);
            steps.add(new Step(sql, statement));
            return statement;
        }

        void query(String sql, Row... snapshots) throws SQLException {
            ResultSet result = rows(snapshots);
            when(add(sql).executeQuery()).thenReturn(result);
        }

        void queryWithHash(String sql, Row snapshot, AtomicReference<String> boundHash) throws SQLException {
            when(add(sql).executeQuery()).thenAnswer(call -> rows(snapshot.withHash(boundHash.get())));
        }

        PreparedStatement update(String sql) throws SQLException {
            var statement = add(sql);
            when(statement.executeUpdate()).thenReturn(1);
            return statement;
        }

        void finished() {
            assertTrue(steps.isEmpty(), () -> "Unexecuted JDBC steps: " + Arrays.toString(steps.stream().map(Step::sql).toArray()));
            if (!mockingDetails(jdbc.driver).getInvocations().isEmpty()) assertTrue(jdbc.closed.get());
        }
    }
}
