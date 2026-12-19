package jp.jobridge.attendance.config;

import static jp.jobridge.attendance.config.Imp02CdDatabaseEntry.Result.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import jp.jobridge.attendance.config.DatabaseConnectionFactory.Imp02CdBootstrapResult;
import jp.jobridge.attendance.config.DatabaseConnectionFactory.Imp02CdCleanup;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(15)
class Imp02CdDatabaseEntryTests {
    private static final String[] ARGS = {"--imp02cd-connection-check", "--environment=home", "--target=cd_it"};
    private static final String[] BUSINESS = {"--imp02cd-business", "--environment=home", "--target=cd_it"};
    private static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_cd_it";
    private static final String USER = "jobridge_cd_it_app";
    private static final String ACCOUNT = USER + "@localhost";
    private static final String VERIFY_ACCOUNT = "jobridge_cd_it_verify@localhost";
    private static final String VERSION = "10.11.20-MariaDB";
    private static final String DIRECTORY = "C:\\dev\\codex\\mariadb-isolated\\data\\";
    private static final String LOGIN = "fixture_initial_admin";
    private static final String NAME = "Fixture Initial Administrator";
    private static final String HASH =
            "$argon2id$v=19$m=19456,t=2,p=1$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-14T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void bothFixedHostModesRefuseBeforeConsoleDriverOrApprovalPhrase() {
        var terminal = mock(Imp02CdDatabaseEntry.HostTerminal.class);
        for (String[] args : new String[][]{ARGS, BUSINESS}) {
            assertEquals(GATE_CLOSED, Imp02CdDatabaseEntry.run(args, terminal, () -> fail("driver"),
                    value -> fail("evidence")));
        }
        assertEquals(ARGUMENTS, Imp02CdDatabaseEntry.run(new String[]{ARGS[0], ARGS[1], "--target=test"},
                terminal, () -> fail("driver"), value -> fail("evidence")));
        verifyNoInteractions(terminal);
    }

    @Test
    void businessRequiresDedicatedArgumentsAndAnInteractiveTerminal() {
        var terminal = mock(Imp02CdDatabaseEntry.HostTerminal.class);
        assertEquals(ARGUMENTS, Imp02CdDatabaseEntry.runBusiness(ARGS, terminal, () -> fail("driver"),
                value -> fail("evidence"), (driver, password, verifier, runId, evidence) -> fail("cases")));
        assertEquals(CONSOLE_REQUIRED, Imp02CdDatabaseEntry.runBusiness(BUSINESS, null, () -> fail("driver"),
                value -> fail("evidence"), (driver, password, verifier, runId, evidence) -> fail("cases")));
        verifyNoInteractions(terminal);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void businessRejectsWrongRunIdTargetPrincipalOrApprovalBeforeCredentials(int position) {
        var terminal = new BusinessTerminal();
        terminal.answers[position] = position == 0 ? "invalid-run-id" : "unexpected";
        var expected = position == 0 ? RUN_ID : position < 6 ? TARGET : APPROVAL_REQUIRED;
        assertEquals(expected, Imp02CdDatabaseEntry.runBusiness(BUSINESS, terminal, () -> fail("driver"),
                value -> fail("evidence"), (driver, password, verifier, runId, evidence) -> fail("cases")));
        assertEquals(0, terminal.passwordReads);
    }

    @Test
    void businessRejectsEqualPasswordsAndErasesBothBeforeDriverSelection() {
        var terminal = new BusinessTerminal();
        terminal.reader = terminal.writer.clone();
        assertEquals(PASSWORD_REQUIRED, Imp02CdDatabaseEntry.runBusiness(BUSINESS, terminal, () -> fail("driver"),
                value -> fail("evidence"), (driver, password, verifier, runId, evidence) -> fail("cases")));
        assertArrayEquals(new char[terminal.writer.length], terminal.writer);
        assertArrayEquals(new char[terminal.reader.length], terminal.reader);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void businessDispatchesAfterTwoVerifiedLoansAndErasesCredentialsWithoutPrintingThem(boolean succeeds) throws Exception {
        var terminal = new BusinessTerminal();
        var app = new Jdbc();
        var verify = new Jdbc();
        when(verify.fixture.rows.getString(4)).thenReturn(VERIFY_ACCOUNT);
        var connector = mock(Driver.class);
        var principals = new ArrayList<String>();
        when(connector.connect(eq(URL), any())).thenAnswer(call -> {
            Properties properties = call.getArgument(1);
            String username = properties.getProperty("user");
            principals.add(username);
            if (USER.equals(username)) {
                assertEquals("writer-fixture", properties.getProperty("password"));
                return app.fixture.connection;
            }
            assertEquals("jobridge_cd_it_verify", username);
            assertEquals("reader-fixture", properties.getProperty("password"));
            return verify.fixture.connection;
        });
        var messages = new ArrayList<String>();
        var dispatched = new AtomicInteger();
        assertEquals(succeeds ? PASS : STOPPED, Imp02CdDatabaseEntry.runBusiness(BUSINESS, terminal, () -> connector,
                messages::add, (driver, password, verifier, runId, evidence) -> {
                    dispatched.incrementAndGet();
                    assertSame(connector, driver);
                    assertEquals("writer-fixture", password);
                    assertNotNull(verifier);
                    assertEquals("ready01", runId);
                    assertTrue(app.closed.get());
                    assertFalse(verify.closed.get());
                    if (!succeeds) throw new SQLException("reader-fixture writer-fixture");
                }));
        assertEquals(1, dispatched.get());
        assertEquals(List.of("jobridge_cd_it_verify", USER), principals);
        assertTrue(verify.closed.get());
        assertArrayEquals(new char[terminal.writer.length], terminal.writer);
        assertArrayEquals(new char[terminal.reader.length], terminal.reader);
        var expectedMessages = new ArrayList<>(List.of("RUN_ID=ready01 PHASE=CONNECTION START",
                "RUN_ID=ready01 PHASE=CONNECTION PASS"));
        if (succeeds) expectedMessages.add("RUN_ID=ready01 PHASE=RELEASE PASS");
        assertEquals(expectedMessages, messages);
    }

    @Test
    void fixedHomeTestLoanUsesExpectedDriverSettingsAndReleasesConnection() throws Exception {
        var jdbc = new Jdbc();
        var terminal = new Terminal();
        when(jdbc.driver.connect(anyString(), any())).thenAnswer(call -> {
            assertEquals(URL, call.getArgument(0));
            Properties properties = call.getArgument(1);
            assertEquals(USER, properties.getProperty("user"));
            assertEquals("fixture", properties.getProperty("password"));
            assertEquals("false", properties.getProperty("allowMultiQueries"));
            assertEquals("false", properties.getProperty("permitRedirect"));
            return jdbc.fixture.connection;
        });

        assertEquals(PASS, Imp02CdDatabaseEntry.checkConnection(ARGS, terminal, () -> jdbc.driver));
        assertArrayEquals(new char[7], terminal.password);
        assertTrue(jdbc.closed.get());
        verify(jdbc.driver).connect(eq(URL), any());
        verify(jdbc.fixture.connection, never()).prepareStatement(anyString());
        verify(jdbc.fixture.statement, atLeast(3)).executeQuery(startsWith("SELECT VERSION(),"));
    }

    @Test
    void rejectsOtherModesAndMissingConsoleBeforeRequestingDriver() {
        var terminal = new Terminal();
        for (String[] args : new String[][]{null, {}, {ARGS[0], "--environment=school", ARGS[2]},
                {ARGS[0], ARGS[1], "--target=dev"}, {ARGS[0], ARGS[1], ARGS[2], "--sql=SELECT 1"}}) {
            assertEquals(ARGUMENTS, Imp02CdDatabaseEntry.checkConnection(args, terminal, () -> fail("driver")));
        }
        assertEquals(CONSOLE_REQUIRED, Imp02CdDatabaseEntry.checkConnection(ARGS, null, () -> fail("driver")));
        assertEquals(0, terminal.lines);
        assertFalse(terminal.passwordRead);
    }

    @ParameterizedTest
    @CsvSource({"0,jdbc:mariadb://localhost:3307/jobridge_attendance_cd_it", "1,10.4.32-MariaDB",
            "0,jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_test",
            "2,C:/xampp/mysql/data", "3,root@localhost", "3,jobridge_test_migrator@localhost",
            "3,jobridge_test_app@remote", "3,jobridge_test_app@localhost", "3,jobridge_cd_it_verify@localhost",
            "3,jobridge_cd_it_migrator@localhost"})
    void rejectsUnapprovedTargetOrPrincipalBeforePassword(int index, String value) {
        var terminal = new Terminal();
        terminal.answers[index] = value;
        assertEquals(TARGET, Imp02CdDatabaseEntry.checkConnection(ARGS, terminal, () -> fail("driver")));
        assertFalse(terminal.passwordRead);
    }

    @Test
    void rejectsUnconfirmedOperatorAndMissingPasswordBeforeRequestingDriver() {
        var terminal = new Terminal();
        terminal.answers[4] = "UNCONFIRMED";
        assertEquals(APPROVAL_REQUIRED, Imp02CdDatabaseEntry.checkConnection(ARGS, terminal, () -> fail("driver")));
        assertFalse(terminal.passwordRead);
        var missing = new Terminal();
        missing.password = null;
        assertEquals(PASSWORD_REQUIRED, Imp02CdDatabaseEntry.checkConnection(ARGS, missing, () -> fail("driver")));
    }

    @ParameterizedTest
    @CsvSource({"1,99.0-MariaDB", "2,3306", "3,jobridge_attendance_dev", "3,jobridge_attendance_test",
            "4,jobridge_test_migrator@localhost", "4,jobridge_cd_it_verify@localhost",
            "5,C:/xampp/mysql/data"})
    void rejectsWrongPhysicalIdentityWithoutInitializationAndClosesIt(int column, String value) throws Exception {
        var jdbc = new Jdbc();
        when(jdbc.fixture.rows.getString(column)).thenReturn(value);
        var terminal = new Terminal();
        assertEquals(STOPPED, Imp02CdDatabaseEntry.checkConnection(ARGS, terminal, () -> jdbc.driver));
        assertArrayEquals(new char[7], terminal.password);
        assertTrue(jdbc.closed.get());
        verify(jdbc.fixture.statement, never()).executeUpdate(anyString());
        verify(jdbc.driver).connect(eq(URL), any());
    }

    @Test
    void mismatchedBorrowedIdentityPreventsTheLoanAndClosesThePhysicalConnection() throws Exception {
        var jdbc = new Jdbc();
        when(jdbc.fixture.rows.getString(4)).thenReturn(ACCOUNT, ACCOUNT, ACCOUNT, "root@localhost");
        assertEquals(STOPPED, Imp02CdDatabaseEntry.checkConnection(ARGS, new Terminal(), () -> jdbc.driver));
        assertTrue(jdbc.closed.get());
        verify(jdbc.fixture.connection, never()).prepareStatement(anyString());
    }

    @Test
    void loanRejectionStopsLaterOperationsAndDiscardsTheConnection() throws Exception {
        var jdbc = new Jdbc();
        when(jdbc.fixture.rows.getString(4)).thenReturn(ACCOUNT, ACCOUNT, ACCOUNT, "root@localhost");
        try (var business = DatabaseConnectionFactory.prepareImp02CdBusiness("fixture", jdbc.driver, CLOCK)) {
            assertThrows(SQLException.class, business::checkConnection);
            assertThrows(SQLException.class, business::checkConnection);
            assertEquals(Outcome.NOT_STARTED, business.authentication().recordDeniedAttempt(Reason.UNKNOWN_LOGIN,
                    null, CLOCK.instant()));
        }
        verify(jdbc.driver).connect(eq(URL), any());
        verify(jdbc.fixture.connection, never()).prepareStatement(anyString());
        assertTrue(jdbc.closed.get());
    }

    @Test
    void secondPhysicalConnectionIsValidatedAndFailureRetiresBothConnections() throws Exception {
        var first = new Jdbc();
        var second = new Jdbc();
        when(first.driver.connect(eq(URL), any())).thenReturn(first.fixture.connection, second.fixture.connection);
        when(second.fixture.rows.getString(4)).thenReturn(ACCOUNT, ACCOUNT, ACCOUNT, "root@localhost");
        var firstWork = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var query = first.query(StaffJdbcSql.SUMMARIES, mock(ResultSet.class));
        when(query.executeQuery()).thenAnswer(call -> {
            firstWork.countDown();
            await(release);
            return mock(ResultSet.class);
        });
        try (var business = DatabaseConnectionFactory.prepareImp02CdBusiness("fixture", first.driver, CLOCK);
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var active = workers.submit(() -> assertThrows(IllegalStateException.class, business.staff()::findAllSummaries));
            try {
                await(firstWork);
                assertThrows(SQLException.class, business::checkConnection);
                assertThrows(SQLException.class, business::checkConnection);
            } finally {
                release.countDown();
            }
            active.get(5, TimeUnit.SECONDS);
        }
        verify(first.driver, times(2)).connect(eq(URL), any());
        verify(second.fixture.connection, never()).prepareStatement(anyString());
        verify(first.fixture.connection, never()).commit();
        assertTrue(first.closed.get());
        assertTrue(second.closed.get());
    }

    @Test
    void manualCheckReportsUnconfirmedCleanupSeparately() throws Exception {
        var jdbc = new Jdbc();
        failCloseOnce(jdbc);
        var terminal = new Terminal();
        assertEquals(CLEANUP_FAILED, Imp02CdDatabaseEntry.checkConnection(ARGS, terminal, () -> jdbc.driver));
        assertArrayEquals(new char[7], terminal.password);
        verify(jdbc.driver).connect(eq(URL), any());
    }

    @Test
    void driverFailureStopsWithoutRetryAndClearsPassword() throws Exception {
        var jdbc = new Jdbc();
        when(jdbc.driver.connect(anyString(), any())).thenThrow(new SQLException("synthetic password text"));
        var terminal = new Terminal();
        assertEquals(STOPPED, Imp02CdDatabaseEntry.checkConnection(ARGS, terminal, () -> jdbc.driver));
        assertArrayEquals(new char[7], terminal.password);
        verify(jdbc.driver).connect(eq(URL), any());
    }

    @Test
    void businessPoolUsesExistingRepositoryForStaffAndAuthentication() throws Exception {
        var jdbc = new Jdbc();
        jdbc.query(StaffJdbcSql.SUMMARIES, mock(ResultSet.class));
        PreparedStatement audit = jdbc.update(StaffJdbcSql.AUDIT_UNKNOWN);
        try (var business = DatabaseConnectionFactory.prepareImp02CdBusiness("fixture", jdbc.driver, CLOCK)) {
            assertEquals(List.of(), business.staff().findAllSummaries());
            assertEquals(Outcome.DENIED, business.authentication().recordDeniedAttempt(Reason.UNKNOWN_LOGIN, null,
                    CLOCK.instant()));
        }
        verify(audit).executeUpdate();
        verify(jdbc.fixture.connection, times(2)).commit();
        verify(jdbc.fixture.connection, never()).prepareStatement(StaffManagementSql.BOOTSTRAP_AUDIT);
        assertTrue(jdbc.closed.get());
    }

    @Test
    void bootstrapWithExistingStaffStopsBeforeInsert() throws Exception {
        var jdbc = new Jdbc();
        jdbc.query(StaffManagementSql.LOCK_ALL, administrator());
        assertEquals(Status.DENIED, bootstrap(jdbc).status());
        verify(jdbc.fixture.connection, never()).prepareStatement(StaffManagementSql.INSERT);
        verify(jdbc.fixture.connection, never()).prepareStatement(StaffManagementSql.BOOTSTRAP_AUDIT);
        assertTrue(jdbc.closed.get());
    }

    enum Failure { NONE, CONNECT, AUDIT, COMMIT, SHUTDOWN, AUDIT_AND_SHUTDOWN, IDENTITY_AND_SHUTDOWN,
        COMMIT_AND_SHUTDOWN, RETURN_VALIDATION }

    @ParameterizedTest
    @EnumSource(Failure.class)
    void bootstrapReusesAtomicRepositoryTransactionAndDoesNotRetry(Failure failure) throws Exception {
        var jdbc = new Jdbc();
        PreparedStatement scan = jdbc.query(StaffManagementSql.LOCK_ALL, mock(ResultSet.class));
        PreparedStatement insert = jdbc.update(StaffManagementSql.INSERT);
        PreparedStatement select = jdbc.query(StaffManagementSql.LOCK_LOGIN, administrator());
        PreparedStatement audit = jdbc.update(StaffManagementSql.BOOTSTRAP_AUDIT);
        var connection = jdbc.fixture.connection;
        switch (failure) {
            case CONNECT -> when(jdbc.driver.connect(anyString(), any())).thenThrow(new SQLException("synthetic"));
            case AUDIT, AUDIT_AND_SHUTDOWN -> when(audit.executeUpdate()).thenThrow(new SQLException("synthetic"));
            case COMMIT, COMMIT_AND_SHUTDOWN -> doThrow(new SQLException("synthetic")).when(connection).commit();
            case IDENTITY_AND_SHUTDOWN -> when(jdbc.fixture.rows.getString(4)).thenReturn("root@localhost");
            case RETURN_VALIDATION -> when(jdbc.fixture.rows.getString(4))
                    .thenReturn(ACCOUNT, ACCOUNT, ACCOUNT, ACCOUNT, "root@localhost");
            case NONE, SHUTDOWN -> { }
        }
        boolean cleanupFailure = switch (failure) {
            case SHUTDOWN, AUDIT_AND_SHUTDOWN, IDENTITY_AND_SHUTDOWN, COMMIT_AND_SHUTDOWN -> true;
            default -> false;
        };
        if (cleanupFailure) failCloseOnce(jdbc);

        var result = bootstrap(jdbc);
        assertEquals(switch (failure) {
            case NONE, SHUTDOWN -> Status.SUCCESS;
            case CONNECT, IDENTITY_AND_SHUTDOWN -> Status.NOT_STARTED;
            case AUDIT, AUDIT_AND_SHUTDOWN -> Status.ROLLED_BACK;
            case COMMIT, COMMIT_AND_SHUTDOWN -> Status.COMMIT_UNKNOWN;
            case RETURN_VALIDATION -> Status.COMMITTED_UNSAFE;
        }, result.transaction());
        assertEquals(cleanupFailure ? Imp02CdCleanup.FAILED : Imp02CdCleanup.VERIFIED, result.cleanup());
        if (failure == Failure.SHUTDOWN) {
            assertEquals(Status.COMMITTED_UNSAFE, result.status());
        } else {
            assertEquals(result.transaction(), result.status());
        }
        verify(jdbc.driver).connect(eq(URL), any());
        if (failure == Failure.CONNECT || failure == Failure.IDENTITY_AND_SHUTDOWN) {
            verify(connection, never()).prepareStatement(anyString());
            return;
        }
        var order = inOrder(scan, insert, select, audit, connection);
        order.verify(scan).executeQuery();
        order.verify(insert).executeUpdate();
        order.verify(select).executeQuery();
        order.verify(audit).executeUpdate();
        if (failure == Failure.AUDIT || failure == Failure.AUDIT_AND_SHUTDOWN) {
            order.verify(connection).rollback();
            verify(connection, never()).commit();
        } else {
            order.verify(connection).commit();
        }
        verify(insert).executeUpdate();
        verify(audit).executeUpdate();
        assertTrue(jdbc.closed.get());
    }

    @Test
    void concurrentBootstrapUsesLockingScanAndOnlyEmptySnapshotCanInsert() throws Exception {
        var first = new Jdbc();
        var second = new Jdbc();
        var firstAudit = new CountDownLatch(1);
        var secondScan = new CountDownLatch(1);
        var committed = new CountDownLatch(1);
        first.query(StaffManagementSql.LOCK_ALL, mock(ResultSet.class));
        var insert = first.update(StaffManagementSql.INSERT);
        first.query(StaffManagementSql.LOCK_LOGIN, administrator());
        var audit = first.update(StaffManagementSql.BOOTSTRAP_AUDIT);
        var scan = second.query(StaffManagementSql.LOCK_ALL, administrator());
        var committedRow = scan.executeQuery();
        when(audit.executeUpdate()).thenAnswer(call -> { firstAudit.countDown(); await(secondScan); return 1; });
        doAnswer(call -> { committed.countDown(); return null; }).when(first.fixture.connection).commit();
        // Emulate the lock wait and post-commit snapshot. MariaDB gap locks are covered by later IT.
        when(scan.executeQuery()).thenAnswer(call -> { secondScan.countDown(); await(committed); return committedRow; });
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var winner = workers.submit(() -> bootstrap(first));
            await(firstAudit);
            var denied = workers.submit(() -> bootstrap(second));
            assertEquals(Status.SUCCESS, winner.get(6, TimeUnit.SECONDS).transaction());
            assertEquals(Status.DENIED, denied.get(6, TimeUnit.SECONDS).transaction());
        }
        verify(insert).setString(4, "ADMIN");
        verify(audit).executeUpdate();
        verify(second.fixture.connection, never()).prepareStatement(StaffManagementSql.INSERT);
        assertTrue(first.closed.get());
        assertTrue(second.closed.get());
    }

    private static void failCloseOnce(Jdbc jdbc) throws SQLException {
        doThrow(new SQLException("synthetic")).doAnswer(call -> {
            jdbc.closed.set(true);
            return null;
        }).when(jdbc.fixture.connection).close();
    }

    static void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(3, TimeUnit.SECONDS)) throw new AssertionError("fixture deadline");
    }

    private static Imp02CdBootstrapResult bootstrap(Jdbc jdbc) {
        return Imp02CdDatabaseEntry.initializeTestAdministrator(jdbc.driver, "fixture", LOGIN, NAME, HASH, CLOCK);
    }

    private static ResultSet administrator() throws SQLException {
        var rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getLong("id")).thenReturn(7L);
        when(rows.getLong("version")).thenReturn(1L);
        when(rows.getLong("auth_version")).thenReturn(1L);
        when(rows.getLong("created_at_epoch_ms")).thenReturn(CLOCK.millis());
        when(rows.getLong("updated_at_epoch_ms")).thenReturn(CLOCK.millis());
        when(rows.getString("login_id")).thenReturn(LOGIN);
        when(rows.getString("name")).thenReturn(NAME);
        when(rows.getString("role")).thenReturn("ADMIN");
        when(rows.getString("password_hash")).thenReturn(HASH);
        when(rows.getInt("is_active")).thenReturn(1);
        when(rows.getInt("must_change_password")).thenReturn(1);
        var nullValue = new AtomicBoolean();
        doAnswer(call -> {
            nullValue.set(true);
            return 0L;
        }).when(rows).getLong("locked_until_epoch_ms");
        when(rows.wasNull()).thenAnswer(call -> nullValue.getAndSet(false));
        return rows;
    }

    private static final class BusinessTerminal implements Imp02CdDatabaseEntry.HostTerminal {
        final String[] answers = {"ready01", URL, VERSION, DIRECTORY, ACCOUNT, VERIFY_ACCOUNT,
                "VERIFIED ALL 14 TABLES EMPTY AND NO OTHER WRITER", "APPROVE IMP02CD HOME CD_IT EMPTY EXCLUSIVE NONADMIN"};
        final char[] writer = "writer-fixture".toCharArray();
        char[] reader = "reader-fixture".toCharArray();
        int lines;
        int passwordReads;

        @Override public String line(String prompt) { return answers[lines++]; }
        @Override public char[] password() { passwordReads++; return writer; }
        @Override public char[] verifyPassword() { passwordReads++; return reader; }
    }

    private static final class Terminal implements C06DatabaseEntry.Terminal {
        final String[] answers = {URL, VERSION, DIRECTORY, ACCOUNT, Imp02CdDatabaseEntry.APPROVAL};
        char[] password = "fixture".toCharArray();
        int lines;
        boolean passwordRead;

        @Override public String line(String prompt) { return answers[lines++]; }
        @Override public char[] password() {
            passwordRead = true;
            return password;
        }
    }

    static final class Jdbc {
        final DatabaseSessionValidatorTests.Fixture fixture = new DatabaseSessionValidatorTests.Fixture();
        final Driver driver = mock(Driver.class);
        final AtomicBoolean closed = new AtomicBoolean();

        Jdbc() throws SQLException {
            var calls = new AtomicInteger();
            when(fixture.rows.next()).thenAnswer(call -> calls.getAndIncrement() % 2 == 0);
            when(fixture.rows.getString(1)).thenReturn(VERSION);
            when(fixture.rows.getString(3)).thenReturn("jobridge_attendance_cd_it");
            when(fixture.rows.getString(4)).thenReturn(ACCOUNT);
            when(fixture.rows.getString(5)).thenReturn(DIRECTORY);
            when(driver.connect(eq(URL), any())).thenReturn(fixture.connection);
            when(fixture.connection.isClosed()).thenAnswer(call -> closed.get());
            doAnswer(call -> { closed.set(true); return null; }).when(fixture.connection).close();
            var autoCommit = new AtomicBoolean(true);
            when(fixture.connection.getAutoCommit()).thenAnswer(call -> autoCommit.get());
            doAnswer(call -> { autoCommit.set(call.getArgument(0)); return null; })
                    .when(fixture.connection).setAutoCommit(anyBoolean());
        }

        PreparedStatement query(String sql, ResultSet rows) throws SQLException {
            var statement = mock(PreparedStatement.class);
            when(fixture.connection.prepareStatement(sql)).thenReturn(statement);
            when(statement.executeQuery()).thenReturn(rows);
            return statement;
        }

        PreparedStatement update(String sql) throws SQLException {
            var statement = mock(PreparedStatement.class);
            when(fixture.connection.prepareStatement(sql)).thenReturn(statement);
            when(statement.executeUpdate()).thenReturn(1);
            return statement;
        }
    }
}
