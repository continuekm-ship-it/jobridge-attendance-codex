package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class C06DatabaseEntryTests {
    private static final String[] ARGS = {"--c06-t08-t16", "--target=test"};
    private static final String VERSION = "10.11.20-MariaDB";
    private static final String DATADIR = "C:\\dev\\codex\\mariadb-isolated\\data\\";
    private static final String APPROVE = "APPROVE C06 T08-T16 TEST EMPTY EXCLUSIVE";
    private static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_test";
    private static final String INSERT_USER = "INSERT INTO `users` (`name`) VALUES (?)";
    private static final String CONSTRAINT = "chk_users_status";
    private static final String SECRET = "fixture-only-secret";
    private static final C06DatabaseEntry.Case T14 = C06DatabaseEntry.CASES.stream()
            .filter(item -> "T14".equals(item.management())).findFirst().orElseThrow();

    @Test
    void schoolRequiresItsOwnTargetAndConfirmationBeforeDriver() throws Exception {
        String[] args = {ARGS[0], ARGS[1], "--environment=school"};
        @SuppressWarnings("unchecked")
        Supplier<Driver> driver = mock(Supplier.class);
        var lines = new ArrayList<String>();
        var old = terminal("C06-FAKE", VERSION, DATADIR, APPROVE);
        assertFalse(entry(args, old, driver, lines));
        var wrongApproval = terminal("C06-FAKE", DatabaseEnvironment.SCHOOL_VERSION,
                DatabaseEnvironment.SCHOOL_DATADIR, APPROVE);
        assertFalse(entry(args, wrongApproval, driver, lines));
        verifyNoInteractions(driver);
        verify(wrongApproval, never()).password();
        var school = terminal("C06-FAKE", DatabaseEnvironment.SCHOOL_VERSION,
                DatabaseEnvironment.SCHOOL_DATADIR, "APPROVE SCHOOL C06 T08-T16 TEST EMPTY EXCLUSIVE");
        when(driver.get()).thenThrow(new IllegalStateException("fixture stops before any connection"));
        assertFalse(entry(args, school, driver, lines));
        verify(driver).get();
        verify(school, never()).password();
    }

    @Test
    void ordinaryJUnitAndApplicationConnectionRemainFixedRefusals() {
        var ordinary = new FoundationDatabaseIT();
        assertThrows(IllegalStateException.class, ordinary::requireApprovedEnvironment);
        for (var item : C06DatabaseEntry.CASES) {
            assertThrows(IllegalStateException.class, () -> item.trial().run(ordinary), item.id());
        }
        @SuppressWarnings("unchecked")
        Supplier<Connection> creator = mock(Supplier.class);
        assertThrows(IllegalStateException.class, () -> DatabaseConnectionFactory.openApprovedConnection(creator));
        verifyNoInteractions(creator);
    }

    @Test
    void realEntryRequiresTheConnectorNoLoggerModeWithoutCreatingADriver() {
        assertDoesNotThrow(() -> C06DatabaseEntry.requireQuietDriver(Map.of("mariadb.logging.disable", "true")::get));
        assertThrows(IllegalStateException.class, () -> C06DatabaseEntry.requireQuietDriver(name -> null));
        assertThrows(IllegalStateException.class, () -> C06DatabaseEntry.requireQuietDriver(Map.of(
                "mariadb.logging.disable", "true", "mariadb.logging.fallback", "JDK")::get));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NON_INTERACTIVE", "DEV", "ROOT", "MIGRATOR", "EXTERNAL_URL", "RUN_ID",
            "VERSION", "DATADIR", "UNAPPROVED", "T17", "T18", "T19"})
    void inputRejectionNeverReachesDriverOrPassword(String variant) throws Exception {
        var terminal = terminal("RUN_ID".equals(variant) ? "bad/input" : "C06-FAKE",
                "VERSION".equals(variant) ? "10.11.19-MariaDB" : VERSION,
                "DATADIR".equals(variant) ? "C:/outside/" : DATADIR,
                "UNAPPROVED".equals(variant) ? "YES" : APPROVE);
        String[] arguments = switch (variant) {
            case "DEV" -> new String[]{ARGS[0], "--target=dev"};
            case "ROOT" -> new String[]{ARGS[0], ARGS[1], "--user=root"};
            case "MIGRATOR" -> new String[]{ARGS[0], ARGS[1], "--user=jobridge_test_migrator"};
            case "EXTERNAL_URL" -> new String[]{ARGS[0], ARGS[1], "--url=jdbc:mariadb://example.invalid/test"};
            case "T17", "T18", "T19" -> new String[]{ARGS[0], ARGS[1], "--case=" + variant};
            default -> ARGS;
        };
        @SuppressWarnings("unchecked")
        Supplier<Driver> driver = mock(Supplier.class);
        var lines = new ArrayList<String>();
        assertFalse(entry(arguments, "NON_INTERACTIVE".equals(variant) ? null : terminal, driver, lines));
        verifyNoInteractions(driver);
        verify(terminal, never()).password();
        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().startsWith("C06_STATUS=FAIL"));
    }

    @Test
    void fixedOrderAndStopMarkSubsequentCasesNotRun() throws Exception {
        assertEquals(List.of("T08", "T08", "T08", "T09", "T09", "T09", "T09", "T09", "T09", "T09", "T09",
                "T09", "T09", "T09", "T09", "T09", "T09", "T09", "T09", "T09", "T10", "T10", "T11", "T12",
                "T13", "T14", "T15", "T16"), C06DatabaseEntry.CASES.stream().map(C06DatabaseEntry.Case::management).toList());
        assertEquals(28, C06DatabaseEntry.CASES.stream().map(C06DatabaseEntry.Case::id).distinct().count());
        assertEquals(List.of("t08ForeignKeysAndRestrict", "t08AllForeignKeyDefinitions", "t08AllMissingParents",
                "t09_users", "t09_staff", "t09_terminals", "t09_user_schedules", "t09_daily_schedules",
                "t09_user_status_history", "t09_attendance", "t09_attendance_history", "t09_qr_credentials",
                "t09_qr_requests", "t09_qr_scan_state", "t09_operation_logs", "t09_settings", "t09_backup_history",
                "t09AdditionalMasterAndScheduleCases", "t09AdditionalAttendanceAndHistoryCases",
                "t09AdditionalQrAndOperationCases", "t10Boundaries", "t10AdditionalBoundaries", "t11ActiveAttendanceUnique",
                "t12RestoreConflict", "t13ActiveQrUnique", "t14CommitAcrossConnections", "t15FullRollback",
                "t16AtomicHistoryFullRollback"), C06DatabaseEntry.CASES.stream().map(C06DatabaseEntry.Case::id).toList());
        var fixture = fake();
        when(fixture.connection.prepareStatement(startsWith("SELECT COUNT(*) FROM `"))).thenAnswer(call -> scalar(0));
        Driver driver = mock(Driver.class);
        when(driver.connect(eq(URL), any())).thenReturn(fixture.connection).thenThrow(new SQLException(SECRET));
        var terminal = terminal("C06-FAKE", VERSION, DATADIR, APPROVE);
        char[] password = SECRET.toCharArray();
        when(terminal.password()).thenReturn(password);
        var output = new ArrayList<String>();

        assertFalse(entry(ARGS, terminal, () -> driver, output));
        assertArrayEquals(new char[password.length], password);
        assertTrue(output.stream().anyMatch(line -> line.contains("CASE_ID=exclusive_empty_schema")
                && line.endsWith("VERDICT=PASS")));
        assertTrue(output.stream().anyMatch(line -> line.contains("CASE_ID=t08ForeignKeysAndRestrict")
                && line.endsWith("VERDICT=FAIL")));
        assertEquals(27, output.stream().filter(line -> line.contains("CASE_ID=t") && line.endsWith("VERDICT=NOT_RUN")).count());
        assertTrue(output.stream().noneMatch(line -> line.contains(SECRET)));
        verify(driver, times(2)).connect(eq(URL), any());
    }

    @Test
    void dispatchesExactlyTwentyEightMethodsThenVerifiesRetainedCounts() throws Exception {
        var output = new ArrayList<String>();
        Driver driver = mock(Driver.class);
        var session = scope(driver, output);
        var trial = mock(FoundationDatabaseIT.class);
        Method method = C06DatabaseEntry.class.getDeclaredMethod("runCases", C06DatabaseEntry.Session.class,
                FoundationDatabaseIT.class);
        method.setAccessible(true);
        assertTrue((boolean) method.invoke(null, session, trial));
        var order = inOrder(trial);
        order.verify(trial).checkRetained(false);
        for (var item : C06DatabaseEntry.CASES) item.trial().run(order.verify(trial));
        order.verify(trial).checkRetained(true);
        order.verifyNoMoreInteractions();
        verifyNoInteractions(driver);
        assertEquals(28, output.stream().filter(line -> line.contains("CASE_ID=t") && line.endsWith("VERDICT=PASS")).count());
        assertEquals(3, output.stream().filter(line -> line.endsWith("VERDICT=NOT_RUN")).count());
    }

    @Test
    void excludedCasesRefuseEvenAStartedFixtureScopeBeforeConnecting() throws Exception {
        Driver driver = mock(Driver.class);
        var excluded = FoundationDatabaseIT.scoped(scope(driver, new ArrayList<>()));
        for (org.junit.jupiter.api.function.Executable operation : List.<org.junit.jupiter.api.function.Executable>of(
                excluded::t17OptimisticLock, excluded::t18RowLockAndRegistration,
                excluded::t19LockTimeout, excluded::t19Deadlock)) {
            assertEquals("C06_CASE_NOT_APPROVED", assertThrows(IllegalStateException.class, operation).getMessage());
        }
        verifyNoInteractions(driver);
    }

    @ParameterizedTest
    @ValueSource(strings = {"URL_IN_SQL", "OTHER_SCHEMA", "SECOND_STATEMENT", "UPDATE_EXTRA", "GENERATED_COLUMN",
            "WRONG_TYPE", "UNBOUND", "UNWRAP"})
    void guardStopsBeforeOutOfScopeExecution(String variant) throws Exception {
        var fixture = fake();
        PreparedStatement raw = mock(PreparedStatement.class);
        when(fixture.connection.prepareStatement(INSERT_USER, Statement.RETURN_GENERATED_KEYS)).thenReturn(raw);
        var session = scope(driver(fixture), new ArrayList<>());
        try (Connection c = session.open()) {
            c.setAutoCommit(false);
            switch (variant) {
                case "URL_IN_SQL" -> assertThrows(SQLException.class,
                        () -> c.prepareStatement("SELECT 'jdbc:mariadb://example.invalid'"));
                case "OTHER_SCHEMA" -> assertThrows(SQLException.class, () -> c.prepareStatement("SELECT * FROM other.users"));
                case "SECOND_STATEMENT" -> assertThrows(SQLException.class,
                        () -> c.prepareStatement("SELECT CONNECTION_ID(); SELECT CONNECTION_ID()"));
                case "UPDATE_EXTRA" -> assertThrows(SQLException.class, () -> c.prepareStatement("UPDATE users SET version=2"));
                case "GENERATED_COLUMN" -> assertThrows(SQLException.class, () -> c.prepareStatement(
                        "INSERT INTO `attendance` (`active_slot`) VALUES (?)", Statement.RETURN_GENERATED_KEYS));
                case "WRONG_TYPE", "UNBOUND" -> {
                    try (var ps = c.prepareStatement(INSERT_USER, Statement.RETURN_GENERATED_KEYS)) {
                        if ("WRONG_TYPE".equals(variant)) assertThrows(SQLException.class, () -> ps.setObject(1, 42L));
                        else assertThrows(SQLException.class, ps::executeUpdate);
                    }
                }
                case "UNWRAP" -> assertThrows(SQLException.class, () -> c.unwrap(Connection.class));
                default -> fail(variant);
            }
            assertTrue(session.stopped());
            assertThrows(SQLException.class, session::open);
            verify(raw, never()).executeUpdate();
        }
    }

    @Test
    void expectedDriverRejectionCanContinueAndUnexpectedDriverFailureStops() throws Exception {
        var fixture = fake();
        PreparedStatement raw = mock(PreparedStatement.class);
        when(fixture.connection.prepareStatement(INSERT_USER, Statement.RETURN_GENERATED_KEYS)).thenReturn(raw);
        when(raw.executeUpdate()).thenThrow(new SQLException("(conn=123) CONSTRAINT `" + CONSTRAINT + "` failed for test",
                "23000", 4025), new SQLException(SECRET, "08006", 1000));
        var output = new ArrayList<String>();
        var session = scope(driver(fixture), output);
        try (Connection c = session.open()) {
            c.setAutoCommit(false);
            SQLException first = assertThrows(SQLException.class, () -> session.withExpected(Set.of(CONSTRAINT),
                    new int[]{4025}, () -> executeInsert(c)));
            assertEquals(CONSTRAINT, FoundationDatabaseIT.observedConstraint(first));
            assertFalse(session.stopped());
            var unexpected = assertThrows(SQLException.class, () -> executeInsert(c));
            assertNull(unexpected.getCause());
            assertTrue(session.stopped());
            assertThrows(SQLException.class, () -> c.prepareStatement("SELECT CONNECTION_ID()"));
        }
        assertTrue(output.stream().noneMatch(line -> line.contains(SECRET)));
        assertFalse(new C06DatabaseEntry.Rejection(Set.of(CONSTRAINT), new int[]{4025})
                .matches("23000", 4025, "UNCONFIRMED"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"COMMIT", "ROLLBACK", "CLOSE"})
    void uncertainFailuresStopNewLendingAndOnlyCleanupCanFollow(String operation) throws Exception {
        var fixture = fake();
        var output = new ArrayList<String>();
        var session = scope(driver(fixture), output);
        Connection c = session.open();
        c.setAutoCommit(false);
        var problem = new SQLException(SECRET, "08006", 1001);
        switch (operation) {
            case "COMMIT" -> {
                doThrow(problem).when(fixture.connection).commit();
                assertThrows(SQLException.class, c::commit);
            }
            case "ROLLBACK" -> {
                doThrow(problem).when(fixture.connection).rollback();
                assertThrows(SQLException.class, c::rollback);
                assertThrows(SQLException.class, c::rollback);
            }
            case "CLOSE" -> doThrow(problem).when(fixture.connection).close();
            default -> fail(operation);
        }
        if ("CLOSE".equals(operation)) assertThrows(SQLException.class, c::close);
        else assertDoesNotThrow(c::close);
        assertTrue(session.stopped());
        assertThrows(SQLException.class, session::open);
        assertTrue(output.stream().noneMatch(line -> line.contains(SECRET)));
        verify(fixture.connection, times(1)).close();
        if ("ROLLBACK".equals(operation)) verify(fixture.connection, times(1)).rollback();
    }

    @Test
    void physicalIdentityDriftIsRejectedBeforeInitializationOrLoan() throws Exception {
        var f = fake();
        when(f.rows.getString(4)).thenReturn("root@localhost");
        var session = scope(driver(f), new ArrayList<>());
        assertThrows(SQLException.class, session::open);
        verify(f.statement, never()).executeUpdate(anyString());
        verify(f.connection, never()).prepareStatement(anyString());
        verify(f.connection).close();
    }

    @Test
    void completeRowIncludesDefaultsAndRejectsChangesWithoutPrintingValues() throws Exception {
        var expected = FoundationDatabaseIT.expectedRow("users", Map.of("name", SECRET,
                "enrollment_start_date", "2026-01-15", "status", "ACTIVE",
                "created_at_epoch_ms", 10L, "updated_at_epoch_ms", 11L), 42L);
        assertEquals("42", expected.getFirst());
        assertNull(expected.get(2));
        assertEquals("1", expected.get(6));
        Connection c = mock(Connection.class);
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        ResultSetMetaData metadata = mock(ResultSetMetaData.class);
        when(c.prepareStatement(anyString())).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getMetaData()).thenReturn(metadata);
        when(metadata.getColumnCount()).thenReturn(expected.size());
        when(rs.getString(anyInt())).thenAnswer(call -> expected.get(call.<Integer>getArgument(0) - 1));
        assertDoesNotThrow(() -> FoundationDatabaseIT.checkCompleteRow(c, "users", expected));
        when(rs.next()).thenReturn(true, false);
        when(rs.getString(7)).thenReturn("2");
        var problem = assertThrows(AssertionError.class,
                () -> FoundationDatabaseIT.checkCompleteRow(c, "users", expected));
        assertFalse(problem.getMessage().contains(SECRET));
    }

    private static C06DatabaseEntry.Terminal terminal(String... lines) {
        var terminal = mock(C06DatabaseEntry.Terminal.class);
        when(terminal.line(anyString())).thenReturn(lines[0], java.util.Arrays.copyOfRange(lines, 1, lines.length));
        return terminal;
    }

    private static boolean entry(String[] args, C06DatabaseEntry.Terminal terminal, Supplier<Driver> driver,
            List<String> lines) throws Exception {
        Method method = C06DatabaseEntry.class.getDeclaredMethod("entry", String[].class,
                C06DatabaseEntry.Terminal.class, Supplier.class, Consumer.class);
        method.setAccessible(true);
        return (boolean) method.invoke(null, args, terminal, driver, (Consumer<String>) lines::add);
    }

    private static C06DatabaseEntry.Session scope(Driver driver, List<String> lines) throws Exception {
        Constructor<C06DatabaseEntry.Session> ctor = C06DatabaseEntry.Session.class.getDeclaredConstructor(
                Driver.class, char[].class, String.class, Consumer.class);
        ctor.setAccessible(true);
        var session = ctor.newInstance(driver, SECRET.toCharArray(), "C06-FAKE", (Consumer<String>) lines::add);
        Method start = C06DatabaseEntry.Session.class.getDeclaredMethod("start", C06DatabaseEntry.Case.class);
        start.setAccessible(true);
        start.invoke(session, T14);
        return session;
    }

    private static Driver driver(DatabaseSessionValidatorTests.Fixture fixture) throws SQLException {
        Driver driver = mock(Driver.class);
        when(driver.connect(eq(URL), any())).thenReturn(fixture.connection);
        return driver;
    }

    private static DatabaseSessionValidatorTests.Fixture fake() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        var auto = new AtomicBoolean(true);
        var closed = new AtomicBoolean();
        var next = new AtomicBoolean();
        when(f.connection.getAutoCommit()).thenAnswer(call -> auto.get());
        when(f.connection.isClosed()).thenAnswer(call -> closed.get());
        doAnswer(call -> { auto.set(call.getArgument(0)); return null; }).when(f.connection).setAutoCommit(anyBoolean());
        doAnswer(call -> { closed.set(true); return null; }).when(f.connection).close();
        when(f.rows.next()).thenAnswer(call -> { boolean old = next.get(); next.set(!old); return !old; });
        when(f.rows.getString(1)).thenReturn(VERSION);
        when(f.rows.getString(3)).thenReturn("jobridge_attendance_test");
        when(f.rows.getString(4)).thenReturn("jobridge_test_app@localhost");
        when(f.rows.getString(5)).thenReturn(DATADIR);
        when(f.rows.getString(15)).thenAnswer(call -> auto.get() ? "1" : "0");
        var id = scalar(77);
        when(f.connection.prepareStatement("SELECT CONNECTION_ID()")).thenReturn(id);
        return f;
    }

    private static PreparedStatement scalar(long value) throws SQLException {
        PreparedStatement ps = mock(PreparedStatement.class);
        ResultSet rs = mock(ResultSet.class);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true);
        when(rs.getLong(1)).thenReturn(value);
        return ps;
    }

    private static void executeInsert(Connection connection) throws SQLException {
        try (var ps = connection.prepareStatement(INSERT_USER, Statement.RETURN_GENERATED_KEYS)) {
            ps.setObject(1, "Synthetic");
            ps.executeUpdate();
        }
    }
}
