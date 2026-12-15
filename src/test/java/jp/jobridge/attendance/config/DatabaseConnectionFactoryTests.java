package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.env.Environment;

class DatabaseConnectionFactoryTests {
    @Test void cdItMigrationPoolRequiresTheExactDedicatedIdentity() {
        var expected = DatabaseSessionValidator.cdItMigrationExpected();
        var driver = org.mockito.Mockito.mock(java.sql.Driver.class);
        assertDoesNotThrow(() -> {
            var source = DatabaseConnectionFactory.preparePool("cd_it", "jobridge_cd_it_migrator", "fixture-only",
                    expected, driver, true, new ValidatingDataSource.Stop());
            source.close();
        });
        var wrong = new DatabaseSessionValidator.Expected(expected.version(), expected.schema(),
                "jobridge_cd_it_app@localhost", expected.dataDirectory(), expected.sqlModes(), expected.environment());
        assertThrows(RuntimeException.class, () -> DatabaseConnectionFactory.preparePool(
                "cd_it", "jobridge_cd_it_app", "fixture-only", wrong, driver, true,
                new ValidatingDataSource.Stop()));
    }

    @Test void cdItRejectsWrongUsernameAndBlankPasswordBeforeDriver() {
        var driver = mock(Driver.class);
        var expected = DatabaseSessionValidator.cdItMigrationExpected();
        for (String user : new String[]{null, "", "root", "jobridge_test_migrator", "jobridge_cd_it_app", "jobridge_cd_it_verify"}) {
            assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionFactory.preparePool(
                    "cd_it", user, "fixture-only", expected, driver, true, new ValidatingDataSource.Stop()));
        }
        for (String password : new String[]{null, "", "  ", "\t"}) {
            assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionFactory.preparePool(
                    "cd_it", "jobridge_cd_it_migrator", password, expected, driver, true, new ValidatingDataSource.Stop()));
        }
        verifyNoInteractions(driver);
    }

    @Test
    void c05Rev04_onlyTheFixedTestMigratorQualifies() {
        assertTrue(DatabaseConnectionFactory.isC05("test", "jobridge_test_migrator@localhost"));
        assertFalse(DatabaseConnectionFactory.isC05("test", "jobridge_test_migrator@fixture"));
        assertFalse(DatabaseConnectionFactory.isC05("test", "jobridge_test_app@localhost"));
        assertFalse(DatabaseConnectionFactory.isC05("dev", "jobridge_dev_migrator@localhost"));
        assertFalse(DatabaseConnectionFactory.isC05("dev", "jobridge_test_migrator@localhost"));
    }

    @Test
    void c05Rev04_physicalBoundaryBlocksNewCallsButKeepsCleanup() throws SQLException {
        var stop = new ValidatingDataSource.Stop();
        var connection = mock(Connection.class);
        var guard = ValidatingDataSource.migrationPhysicalGuard(connection, stop);
        stop.migrationFailed();
        assertThrows(SQLException.class, guard::createStatement);
        assertThrows(SQLException.class, guard::commit);
        assertThrows(SQLException.class, () -> guard.setAutoCommit(true));
        guard.rollback();
        guard.close();
        verify(connection).rollback();
        verify(connection).close();
        verify(connection, never()).createStatement();
        verify(connection, never()).commit();
        verify(connection, never()).setAutoCommit(anyBoolean());
    }

    @Test
    @Timeout(10)
    void c05Rev04_applicationPoolCannotAdoptTheMigrationException() throws SQLException {
        String schema = "jobridge_attendance_test";
        String account = "jobridge_test_app@localhost";
        var fixture = poolFixture(schema, account);
        Driver driver = mock(Driver.class);
        when(driver.connect(anyString(), any())).thenReturn(fixture.connection);
        try (var source = DatabaseConnectionFactory.preparePool("test", "jobridge_test_app", "fixture",
                applicationExpectation(schema, account), driver); var loan = source.getConnection()) {
            assertThrows(IllegalStateException.class, () -> DatabaseConnectionFactory.requireC05MigrationHealthy(source));
            assertThrows(SQLException.class, () -> loan.setCatalog(schema));
            DatabaseConnectionFactory.stopC05Migration(source);
            assertFalse(loan.isClosed());
        }
        verify(fixture.connection, never()).setCatalog(any());
    }

    @Test
    @Timeout(10)
    void stopBetweenConnectAdmissionAndDelegationDoesNotAdmitInitialization() throws SQLException {
        Driver driver = mock(Driver.class);
        String schema = "jobridge_attendance_dev";
        String account = "jobridge_dev_app@fixture";
        var fixture = poolFixture(schema, account);
        var reference = new java.util.concurrent.atomic.AtomicReference<ValidatingDataSource.Stop>();
        var stop = new ValidatingDataSource.Stop(operation -> {
            if (operation == ValidatingDataSource.Stop.Admission.CONNECT) reference.get().releaseFailed();
        });
        reference.set(stop);
        when(driver.connect(anyString(), any())).thenAnswer(ignored -> {
            assertTrue(stop.stopped());
            assertEquals(1, stop.pending());
            return fixture.connection;
        });
        try (var source = DatabaseConnectionFactory.preparePool("dev", "jobridge_dev_app", "fake",
                applicationExpectation(schema, account), driver, stop)) {
            assertThrows(SQLException.class, source::getConnection);
            assertThrows(SQLException.class, source::getConnection);
            verify(driver).connect(anyString(), any());
            verify(fixture.connection, never()).createStatement();
            verify(fixture.connection).close();
            assertEquals(0, stop.pending());
        }
    }

    @Test
    @Timeout(15)
    void blockedDriverDoesNotDelayStopOrStartInitialization() throws Exception {
        Driver driver = mock(Driver.class);
        String schema = "jobridge_attendance_dev";
        String account = "jobridge_dev_app@fixture";
        var fixture = poolFixture(schema, account);
        var stop = new ValidatingDataSource.Stop();
        var started = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(driver.connect(anyString(), any())).thenAnswer(ignored -> {
            started.countDown();
            if (!finish.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new SQLException();
            return fixture.connection;
        });
        try (var source = DatabaseConnectionFactory.preparePool("dev", "jobridge_dev_app", "fake",
                    applicationExpectation(schema, account), driver, stop);
                var tasks = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var acquisition = tasks.submit(() -> assertThrows(SQLException.class, source::getConnection));
            try {
                assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
                tasks.submit(stop::releaseFailed).get(2, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(1, stop.pending());
                assertThrows(SQLException.class, source::getConnection);
            } finally {
                finish.countDown();
            }
            acquisition.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(0, stop.pending());
            verify(driver).connect(anyString(), any());
            verify(fixture.statement, never()).executeUpdate(anyString());
            verify(fixture.connection).close();
        }
    }

    @Test
    @Timeout(12)
    void stoppedPoolRejectsFurtherRefillAndInvalidatesExistingLoan() throws SQLException {
        Driver driver = mock(Driver.class);
        String schema = "jobridge_attendance_dev";
        String account = "jobridge_dev_app@fixture";
        var first = poolFixture(schema, account);
        var failed = poolFixture(schema, account);
        doThrow(new SQLException("fake-secret")).when(failed.statement)
                .executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
        doThrow(new SQLException("fake-close-secret")).when(failed.connection).close();
        var firstLoanReady = new java.util.concurrent.CountDownLatch(1);
        when(driver.connect(anyString(), any())).thenReturn(first.connection).thenAnswer(ignored -> {
            if (!firstLoanReady.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new SQLException();
            return failed.connection;
        });
        try (var source = DatabaseConnectionFactory.preparePool("dev", "jobridge_dev_app", "fake",
                applicationExpectation(schema, account), driver)) {
            var loan = source.getConnection();
            firstLoanReady.countDown();
            assertEquals("DATABASE_PHYSICAL_CLOSE_FAILED:INITIALIZATION_FAILED",
                    assertThrows(SQLException.class, source::getConnection).getMessage());
            assertThrows(SQLException.class, loan::getAutoCommit);
            assertThrows(SQLException.class, source::getConnection);
            assertThrows(SQLException.class, loan::close);
            verify(driver, times(2)).connect(anyString(), any());
        }
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    @Timeout(10)
    void failedPhysicalInitializationNeverLendsConnection(boolean closeFails) throws SQLException {
        Driver driver = mock(Driver.class);
        String schema = "jobridge_attendance_dev";
        String account = "jobridge_dev_app@fixture";
        var fixture = poolFixture(schema, account);
        doThrow(new SQLException("fake-secret")).when(fixture.statement)
                .executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
        if (closeFails) doThrow(new SQLException("fake-close-secret")).when(fixture.connection).close();
        when(driver.connect(anyString(), any())).thenReturn(fixture.connection);
        try (var source = DatabaseConnectionFactory.preparePool("dev", "jobridge_dev_app", "fake",
                applicationExpectation(schema, account), driver)) {
            var error = assertThrows(SQLException.class, source::getConnection);
            assertNull(error.getCause());
            verify(fixture.connection, atLeastOnce()).close();
            if (closeFails) {
                assertEquals("DATABASE_PHYSICAL_CLOSE_FAILED:INITIALIZATION_FAILED", error.getMessage());
                assertEquals(error.getMessage(), assertThrows(SQLException.class, source::getConnection).getMessage());
                verify(driver).connect(anyString(), any());
            } else {
                assertEquals("DATABASE_CONNECTION_REJECTED", error.getMessage());
            }
        }
    }

    @Test
    void rejectsOtherUsersAndTargetsBeforeTouchingDriver() {
        Driver driver = mock(Driver.class);
        var expected = applicationExpectation("jobridge_attendance_dev", "jobridge_dev_app@fixture");
        for (String username : new String[]{"root", "jobridge_dev_migrator", "jobridge_test_app"}) {
            assertThrows(IllegalStateException.class,
                    () -> DatabaseConnectionFactory.preparePool("dev", username, "fake", expected, driver));
        }
        for (var mismatched : new DatabaseSessionValidator.Expected[]{
                applicationExpectation("jobridge_attendance_test", "jobridge_dev_app@fixture"),
                applicationExpectation("jobridge_attendance_dev", "jobridge_dev_app@"),
                applicationExpectation("jobridge_attendance_dev", "jobridge_dev_app@%")}) {
            assertThrows(IllegalStateException.class, () -> DatabaseConnectionFactory.preparePool(
                    "dev", "jobridge_dev_app", "fake", mismatched, driver));
        }
        verifyNoInteractions(driver);
    }

    @Test
    @Timeout(15)
    void hikariValidatesAdditionalPhysicalConnectionsAndEveryLoan() throws SQLException {
        Driver driver = mock(Driver.class);
        String schema = "jobridge_attendance_dev";
        String account = "jobridge_dev_app@fixture";
        String url = "jdbc:mariadb://127.0.0.1:3307/" + schema;
        var expected = applicationExpectation(schema, account);
        var first = poolFixture(schema, account);
        var second = poolFixture(schema, account);
        var replacement = poolFixture(schema, account);
        var calls = new AtomicInteger();
        when(driver.connect(eq(url), any())).thenAnswer(ignored -> switch (calls.getAndIncrement()) {
            case 0 -> first.connection;
            case 1 -> second.connection;
            case 2 -> replacement.connection;
            default -> throw new SQLException("fixture has three connections");
        });
        try (var pool = DatabaseConnectionFactory.preparePool("dev", "jobridge_dev_app", "fake", expected, driver)) {
            var firstLoan = pool.getConnection();
            try (firstLoan; var secondLoan = pool.getConnection()) {
                verify(first.statement, times(4)).executeQuery(anyString());
                verify(second.statement, times(4)).executeQuery(anyString());
                firstLoan.close();
                try (var repeat = pool.getConnection()) {
                    verify(first.statement, times(6)).executeQuery(anyString());
                    verify(second.statement, times(4)).executeQuery(anyString());
                }
                when(first.rows.getString(7)).thenReturn("0");
                assertThrows(SQLException.class, pool::getConnection);
                verify(first.statement, times(8)).executeQuery(anyString());
                verify(first.connection, timeout(3000)).close();
                try (var loan = pool.getConnection()) {
                    verify(replacement.statement, times(4)).executeQuery(anyString());
                    verify(first.statement, times(8)).executeQuery(anyString());
                    verify(second.statement, times(4)).executeQuery(anyString());
                    for (var fixture : new DatabaseSessionValidatorTests.Fixture[]{first, second, replacement}) {
                        verify(fixture.statement).executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
                    }
                }
            }
        }
    }

    private static DatabaseSessionValidator.Expected applicationExpectation(String schema, String account) {
        var fixture = DatabaseSessionValidatorTests.EXPECTED;
        return new DatabaseSessionValidator.Expected(fixture.version(), schema, account,
                fixture.dataDirectory(), fixture.sqlModes());
    }

    private static DatabaseSessionValidatorTests.Fixture poolFixture(String schema, String account)
            throws SQLException {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        when(fixture.rows.getString(3)).thenReturn(schema);
        when(fixture.rows.getString(4)).thenReturn(account);
        var rows = new AtomicInteger();
        when(fixture.rows.next()).thenAnswer(ignored -> rows.getAndIncrement() % 2 == 0);
        return fixture;
    }

    @Test
    void refusesBeforeCallingCreator() {
        var calls = new AtomicInteger();
        var failure = assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.openApprovedConnection(() -> {
                    calls.incrementAndGet(); return mock(Connection.class);
                }));
        assertEquals("POLICY_UNAPPROVED", failure.getMessage());
        assertEquals(0, calls.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"dev", "test", "prod", "default", "unknown"})
    void refusesRuntimeProfile(String profile) {
        var environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[]{profile});
        assertEquals("POLICY_UNAPPROVED", assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.requireDatabaseFree(environment)).getMessage());
    }

    @Test
    void allowsOnlyDatabaseFreeProfiles() {
        var environment = mock(Environment.class);
        when(environment.getActiveProfiles()).thenReturn(new String[0], new String[]{"unit"}, new String[]{"unit", "dev"});
        assertDoesNotThrow(() -> DatabaseConnectionFactory.requireDatabaseFree(environment));
        assertDoesNotThrow(() -> DatabaseConnectionFactory.requireDatabaseFree(environment));
        assertThrows(DatabaseConnectionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.requireDatabaseFree(environment));
    }

    @Test
    void preparesOnlyUnconnectedFixedConfiguration() {
        var config = DatabaseConnectionFactory.prepareConfiguration();
        assertEquals(4, config.getMaximumPoolSize());
        assertEquals(1, config.getMinimumIdle());
        assertEquals(3000L, config.getConnectionTimeout());
        assertEquals(1000L, config.getValidationTimeout());
        assertEquals(600000L, config.getIdleTimeout());
        assertEquals(1800000L, config.getMaxLifetime());
        assertEquals("TRANSACTION_REPEATABLE_READ", config.getTransactionIsolation());
        assertTrue(config.isAutoCommit());
        assertFalse(config.isRegisterMbeans());
        assertFalse(config.isAllowPoolSuspension());
        assertNull(config.getJdbcUrl());
        assertNull(config.getDataSource());
        assertNull(config.getDataSourceClassName());
        assertNull(config.getUsername());
        assertNull(config.getPassword());
        assertEquals("3000", config.getDataSourceProperties().getProperty("connectTimeout"));
        assertEquals("10000", config.getDataSourceProperties().getProperty("socketTimeout"));
        for (String name : new String[]{"allowMultiQueries", "allowLocalInfile", "createDatabaseIfNotExist",
                "permitRedirect", "transactionReplay", "dumpQueriesOnException"}) {
            assertEquals("false", config.getDataSourceProperties().getProperty(name));
        }
    }

    @Test
    void passesValidFakeCandidateWithoutClosingIt() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        assertSame(f.connection, DatabaseConnectionFactory.validateCandidate(f.connection,
                DatabaseSessionValidatorTests.EXPECTED));
        verify(f.connection, never()).close();
    }

    @Test
    void closesRejectedFakeCandidate() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.getString(7)).thenReturn("0");
        assertEquals("FOREIGN_KEYS", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.validateCandidate(f.connection,
                        DatabaseSessionValidatorTests.EXPECTED)).getMessage());
        verify(f.connection).close();
    }

    @Test
    void reportsReleaseFailureWithoutLeakingDriverMessage() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.getString(7)).thenReturn("0");
        doThrow(new SQLException("fake-secret")).when(f.connection).close();
        var failure = assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> DatabaseConnectionFactory.validateCandidate(f.connection, DatabaseSessionValidatorTests.EXPECTED));
        assertEquals("CONNECTION_RELEASE_FAILED", failure.getMessage());
        assertNull(failure.getCause());
    }
}
