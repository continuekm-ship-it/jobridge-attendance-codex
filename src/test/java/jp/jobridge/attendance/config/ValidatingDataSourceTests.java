package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.Connection;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class ValidatingDataSourceTests {
    private static final String FAKE_SQL = "UPDATE fixture_example SET sample = ?";
    private static final String C05_SCHEMA = "jobridge_attendance_test";
    private static final String GET_LOCK = "SELECT GET_LOCK(?,10)";
    private static final String RELEASE_LOCK = "SELECT RELEASE_LOCK('Flyway-123')";

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void c05RetainsReturnValueRejectionWithoutExposingDriverObjects(boolean malformedWarning) throws SQLException {
        var f = new MigrationFixture();
        var rows = mock(ResultSet.class);
        String sql = "SELECT fixture_secret FROM fixture_table";
        when(f.jdbc.statement.executeQuery(sql)).thenReturn(rows);
        var inspected = new AtomicInteger();
        var rawValue = new Object() {
            @Override public String toString() {
                inspected.incrementAndGet();
                return "fixture_secret";
            }
        };
        when(rows.getObject(1)).thenReturn(rawValue);
        var warning = mock(java.sql.SQLWarning.class);
        when(warning.getNextWarning()).thenThrow(new IllegalStateException("fixture_secret"));
        when(f.jdbc.statement.getWarnings()).thenReturn(warning);

        try (var source = f.source(); var loan = source.getConnection(); var statement = loan.createStatement();
                var result = statement.executeQuery(sql)) {
            var failure = malformedWarning
                    ? assertThrows(SQLException.class, statement::getWarnings)
                    : assertThrows(SQLException.class, () -> result.getObject(1));
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
            var first = source.firstMigrationFailure();
            String expected = malformedWarning
                    ? "jdbc=GET_WARNINGS sql=OTHER reason=WARNING_VALUE value=SQL_WARNING"
                    : "jdbc=RESULT_READ sql=OTHER reason=UNSUPPORTED_VALUE value=UNSUPPORTED";
            assertEquals("C05_FIRST phase=LOAN_JDBC kind=CONTROL " + expected, first.code());
            assertThrows(SQLException.class, () -> statement.executeUpdate(sql));
            assertThrows(SQLException.class, source::getConnection);
            assertSame(first, source.firstMigrationFailure());
        }
        verify(f.jdbc.statement, never()).executeUpdate(sql);
        assertEquals(0, inspected.get());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void c05Comp02_05_09_10_11_12_fixedCatalogFollowsFlywayTransactionOrder(boolean commit) throws SQLException {
        var f = new MigrationFixture();
        try (var source = f.source(); var loan = source.getConnection()) {
            loan.setCatalog(C05_SCHEMA);
            loan.setAutoCommit(false);
            assertFalse(loan.getAutoCommit());
            loan.setCatalog(C05_SCHEMA);
            if (commit) loan.commit();
            else loan.rollback();
            loan.setAutoCommit(true);
            assertTrue(loan.getAutoCommit());
            loan.close();
            assertThrows(SQLException.class, () -> loan.setCatalog(C05_SCHEMA));
            source.requireMigrationHealthy();
        }
        verify(f.jdbc.connection, never()).setCatalog(any());
        verify(f.jdbc.connection, times(commit ? 1 : 0)).commit();
        verify(f.jdbc.connection, times(commit ? 0 : 1)).rollback();
        verify(f.jdbc.connection).setAutoCommit(true);
        verifyNoInteractions(f.evict);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.NullAndEmptySource
    @org.junit.jupiter.params.provider.ValueSource(strings = {"jobridge_attendance_dev", "prod", "JOBRIDGE_ATTENDANCE_TEST"})
    void c05Comp08_refusesOtherCatalogs(String catalog) throws SQLException {
        var f = new MigrationFixture();
        try (var source = f.source(); var loan = source.getConnection()) {
            assertThrows(SQLException.class, () -> loan.setCatalog(catalog));
            assertThrows(IllegalStateException.class, source::requireMigrationHealthy);
        }
        verify(f.jdbc.connection, never()).setCatalog(any());
        verify(f.evict).accept(f.jdbc.connection);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {3, 4, 7, 15})
    void c05Comp03_04_rejectsDriftDuringAnActiveLoan(int column) throws SQLException {
        var f = new MigrationFixture();
        try (var source = f.source(); var loan = source.getConnection()) {
            loan.setAutoCommit(false);
            when(f.jdbc.rows.getString(column)).thenReturn("unexpected");
            assertThrows(SQLException.class, () -> loan.setCatalog(C05_SCHEMA));
            assertThrows(SQLException.class, loan::commit);
            loan.rollback();
        }
        verify(f.jdbc.connection, never()).setCatalog(any());
        verify(f.jdbc.connection, never()).setAutoCommit(true);
        verify(f.jdbc.connection, never()).commit();
        verify(f.jdbc.connection).rollback();
    }

    @Test
    void c05Comp01_03_rejectsUndeclaredAutocommitFalseOnLoan() throws SQLException {
        var f = new MigrationFixture();
        f.autoCommit.set(false);
        try (var source = f.source()) {
            assertThrows(SQLException.class, source::getConnection);
            assertThrows(SQLException.class, source::getConnection);
        }
        verify(f.evict).accept(f.jdbc.connection);
        verify(f.jdbc.connection, never()).setAutoCommit(anyBoolean());
    }

    @Test
    void c05Comp06_16_rejectsAbsorbedRestoreFailureAndUnsafeReturn() throws SQLException {
        var f = new MigrationFixture();
        try (var source = f.source(); var loan = source.getConnection()) {
            loan.setAutoCommit(false);
            loan.commit();
            doThrow(new SQLException("fixture-secret")).when(f.jdbc.connection).setAutoCommit(true);
            var failure = assertThrows(SQLException.class, () -> loan.setAutoCommit(true));
            assertFalse(failure.toString().contains("fixture-secret"));
            assertNull(failure.getCause());
            assertThrows(IllegalStateException.class, source::requireMigrationHealthy);
        }
        verify(f.evict).accept(f.jdbc.connection);

        var openTransaction = new MigrationFixture();
        try (var source = openTransaction.source(); var loan = source.getConnection()) {
            loan.setAutoCommit(false);
            assertThrows(SQLException.class, loan::close);
            assertThrows(IllegalStateException.class, source::requireMigrationHealthy);
        }
        verify(openTransaction.evict).accept(openTransaction.jdbc.connection);
        verify(openTransaction.jdbc.connection, never()).setAutoCommit(true);
    }

    @Test
    void c05Comp13_14_15_18_blocksReplayAndBusinessDdlAfterHistoryIndexFailure() throws SQLException {
        var f = new MigrationFixture();
        var other = new MigrationFixture();
        var opens = new AtomicInteger();
        var sql = mock(java.sql.Statement.class);
        when(f.jdbc.connection.createStatement()).thenReturn(f.jdbc.statement, sql);
        doThrow(new SQLException("fixture-secret")).when(sql).execute("CREATE INDEX fixture_idx");
        try (var source = new ValidatingDataSource(() -> opens.getAndIncrement() == 0
                    ? f.jdbc.connection : other.jdbc.connection, f.expected, f.evict, () -> { }, true, null, f.stop, true);
                var loan = source.getConnection(); var statement = loan.createStatement()) {
            // Model Flyway's history creation and its additional attempts after catching the error.
            when(f.jdbc.connection.createStatement()).thenReturn(f.jdbc.statement);
            loan.setAutoCommit(false);
            statement.execute("CREATE TABLE fixture_history");
            assertThrows(SQLException.class, () -> statement.execute("CREATE INDEX fixture_idx"));
            assertThrows(SQLException.class, () -> statement.execute("CREATE INDEX fixture_idx"));
            assertThrows(SQLException.class, () -> statement.execute("CREATE TABLE fixture_v001"));
            assertThrows(SQLException.class, source::getConnection);
            assertThrows(SQLException.class, loan::commit);
            assertThrows(SQLException.class, () -> loan.setAutoCommit(true));
            assertThrows(IllegalStateException.class, source::requireMigrationHealthy);
            loan.rollback();
        }
        verify(sql).execute("CREATE TABLE fixture_history");
        verify(sql).execute("CREATE INDEX fixture_idx");
        verify(sql, never()).execute("CREATE TABLE fixture_v001");
        verify(f.jdbc.connection).rollback();
        verify(f.jdbc.connection, never()).commit();
        verify(f.evict).accept(f.jdbc.connection);
        assertEquals(1, opens.get());
        verify(other.jdbc.connection, never()).isValid(anyInt());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"OK", "ACQUIRE_ZERO", "ACQUIRE_NULL", "ACQUIRE_EMPTY",
            "UNREAD", "WRONG_TARGET", "RELEASE_ZERO", "RELEASE_EXCEPTION"})
    void c05Comp17_checksBothLockResults(String scenario) throws SQLException {
        var f = new MigrationFixture();
        var acquire = mock(java.sql.PreparedStatement.class);
        var release = mock(java.sql.PreparedStatement.class);
        var acquired = mock(ResultSet.class);
        var released = mock(ResultSet.class);
        when(f.jdbc.connection.prepareStatement(GET_LOCK)).thenReturn(acquire);
        when(f.jdbc.connection.prepareStatement(RELEASE_LOCK)).thenReturn(release);
        when(acquire.executeQuery()).thenReturn(acquired);
        when(acquired.next()).thenReturn(!"ACQUIRE_EMPTY".equals(scenario));
        when(acquired.getInt(1)).thenReturn("ACQUIRE_ZERO".equals(scenario) ? 0 : 1);
        when(acquired.wasNull()).thenReturn("ACQUIRE_NULL".equals(scenario));
        when(release.execute()).thenReturn(true);
        when(release.getResultSet()).thenReturn(released);
        when(released.next()).thenReturn(true, false);
        when(released.getInt(1)).thenReturn("RELEASE_ZERO".equals(scenario) ? 0 : 1);
        if ("RELEASE_EXCEPTION".equals(scenario)) when(release.execute()).thenThrow(new SQLException("private"));
        try (var source = f.source(); var loan = source.getConnection()) {
            try (var statement = loan.prepareStatement(GET_LOCK)) {
                statement.setString(1, "WRONG_TARGET".equals(scenario) ? "Flyway-456" : "Flyway-123");
                try (var row = statement.executeQuery()) {
                    if ("ACQUIRE_EMPTY".equals(scenario)) {
                        assertThrows(SQLException.class, row::next);
                    } else {
                        assertTrue(row.next());
                        if (scenario.startsWith("ACQUIRE")) {
                            assertThrows(SQLException.class, () -> row.getInt(1));
                        } else if (!"UNREAD".equals(scenario)) {
                            assertEquals(1, row.getInt(1));
                            assertEquals(1, row.getInt(1)); // Exactly one acquisition for repeated reads.
                            try (var unlock = loan.prepareStatement(RELEASE_LOCK)) {
                                if ("OK".equals(scenario)) assertTrue(unlock.execute());
                                else assertThrows(SQLException.class, unlock::execute);
                            }
                        }
                    }
                }
            }
            loan.close();
            if ("OK".equals(scenario)) source.requireMigrationHealthy();
            else assertThrows(IllegalStateException.class, source::requireMigrationHealthy);
        }
        if ("WRONG_TARGET".equals(scenario)) verify(release, never()).execute();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"SQL", "CATALOG_CHECK", "RESTART"})
    void c05Rev01_endedLoanCannotBeginWorkOrRunAValidationSelect(String afterCommit) throws SQLException {
        var f = new MigrationFixture();
        var statement = mock(java.sql.Statement.class);
        when(f.jdbc.connection.createStatement()).thenReturn(f.jdbc.statement, statement);
        try (var source = f.source(); var loan = source.getConnection(); var sql = loan.createStatement()) {
            when(f.jdbc.connection.createStatement()).thenReturn(f.jdbc.statement);
            loan.setAutoCommit(false);
            loan.commit();
            long checks = mockingDetails(f.jdbc.statement).getInvocations().stream()
                    .filter(call -> "executeQuery".equals(call.getMethod().getName())).count();
            assertThrows(SQLException.class, () -> {
                switch (afterCommit) {
                    case "SQL" -> sql.execute("SELECT 1");
                    case "CATALOG_CHECK" -> loan.setCatalog(C05_SCHEMA);
                    case "RESTART" -> loan.setAutoCommit(false);
                    default -> fail(afterCommit);
                }
            });
            assertThrows(SQLException.class, () -> loan.setAutoCommit(true));
            verify(f.jdbc.statement, times((int) checks)).executeQuery(anyString());
        }
        verify(statement, never()).execute(anyString());
        verify(f.jdbc.connection, never()).setAutoCommit(true);
    }

    @Test
    void c05Rev02_stopDuringValidationDoesNotDelegateItsNextQuery() throws SQLException {
        var f = new MigrationFixture();
        try (var source = f.source(); var loan = source.getConnection()) {
            clearInvocations(f.jdbc.statement);
            when(f.jdbc.connection.getTransactionIsolation()).thenAnswer(ignored -> {
                f.stop.migrationFailed();
                return Connection.TRANSACTION_REPEATABLE_READ;
            });
            assertThrows(SQLException.class, () -> loan.setCatalog(C05_SCHEMA));
            verify(f.jdbc.statement, never()).executeQuery(anyString());
            assertThrows(SQLException.class, source::getConnection);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"BEGIN", "COMMIT", "ROLLBACK"})
    void c05Rev01_failedDriverTransitionCannotAuthorizeRestoration(String phase) throws SQLException {
        var f = new MigrationFixture();
        try (var source = f.source(); var loan = source.getConnection()) {
            if ("BEGIN".equals(phase)) {
                doThrow(new SQLException("uncertain")).when(f.jdbc.connection).setAutoCommit(false);
                assertThrows(SQLException.class, () -> loan.setAutoCommit(false));
            } else {
                loan.setAutoCommit(false);
                if ("COMMIT".equals(phase)) {
                    doThrow(new SQLException("uncertain")).when(f.jdbc.connection).commit();
                    assertThrows(SQLException.class, loan::commit);
                    loan.rollback();
                } else {
                    doThrow(new SQLException("uncertain")).when(f.jdbc.connection).rollback();
                    assertThrows(SQLException.class, loan::rollback);
                }
            }
            assertThrows(SQLException.class, () -> loan.setAutoCommit(true));
            assertThrows(IllegalStateException.class, source::requireMigrationHealthy);
        }
        verify(f.jdbc.connection, never()).setAutoCommit(true);
        verify(f.evict).accept(f.jdbc.connection);
    }
    @Test
    void c05Comp07_20_keepsNormalGuardCatalogRefusal() throws SQLException {
        var f = new MigrationFixture();
        try (var source = new ValidatingDataSource(() -> f.jdbc.connection, f.expected, f.evict,
                () -> { }, true); var loan = source.getConnection()) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> loan.setCatalog(C05_SCHEMA));
            assertThrows(SQLFeatureNotSupportedException.class, () -> loan.setCatalog("other"));
            assertThrows(SQLFeatureNotSupportedException.class, () -> loan.setSchema(C05_SCHEMA));
        }
        verify(f.jdbc.connection, never()).setCatalog(any());
    }

    private static final class MigrationFixture {
        final DatabaseSessionValidatorTests.Fixture jdbc;
        final DatabaseSessionValidator.Expected expected;
        final ValidatingDataSource.Stop stop = new ValidatingDataSource.Stop();
        final java.util.function.Consumer<Connection> evict = mock();
        final java.util.concurrent.atomic.AtomicBoolean autoCommit = new java.util.concurrent.atomic.AtomicBoolean(true);

        MigrationFixture() throws SQLException {
            jdbc = new DatabaseSessionValidatorTests.Fixture();
            var original = DatabaseSessionValidatorTests.EXPECTED;
            expected = new DatabaseSessionValidator.Expected(original.version(), C05_SCHEMA,
                    "jobridge_test_migrator@localhost", original.dataDirectory(), original.sqlModes());
            when(jdbc.rows.getString(3)).thenReturn(expected.schema());
            when(jdbc.rows.getString(4)).thenReturn(expected.account());
            when(jdbc.rows.getString(15)).thenAnswer(ignored -> autoCommit.get() ? "1" : "0");
            when(jdbc.connection.getAutoCommit()).thenAnswer(ignored -> autoCommit.get());
            doAnswer(call -> { autoCommit.set(call.getArgument(0)); return null; })
                    .when(jdbc.connection).setAutoCommit(anyBoolean());
            var cursor = new AtomicInteger();
            when(jdbc.rows.next()).thenAnswer(ignored -> cursor.getAndIncrement() % 2 == 0);
            var closed = new java.util.concurrent.atomic.AtomicBoolean();
            doAnswer(ignored -> { closed.set(true); return null; }).when(jdbc.connection).close();
            when(jdbc.connection.isClosed()).thenAnswer(ignored -> closed.get());
        }

        ValidatingDataSource source() {
            return new ValidatingDataSource(() -> jdbc.connection, expected, evict, () -> { }, true, null, stop, true);
        }
    }

    @Test
    void stoppedHandoffDiscardsEvenAnAlreadyValidatedConnection() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        var reference = new java.util.concurrent.atomic.AtomicReference<ValidatingDataSource.Stop>();
        var stop = new ValidatingDataSource.Stop(operation -> {
            if (operation == ValidatingDataSource.Stop.Admission.HANDOFF) {
                assertEquals(1, reference.get().pending());
                reference.get().releaseFailed();
            }
        });
        reference.set(stop);
        Runnable eviction = mock(Runnable.class);
        try (var source = restricted(f, connection -> eviction.run(), stop)) {
            assertThrows(SQLException.class, source::getConnection);
            assertThrows(SQLException.class, source::getConnection);
        }
        verify(f.statement).executeQuery(anyString());
        verify(f.connection).close();
        verify(eviction).run();
        verify(f.connection, never()).prepareStatement(anyString());
        assertEquals(0, stop.pending());
    }

    @Test
    void permitsAreSingleUseAndCannotBeIssuedAfterStop() throws SQLException {
        var stop = new ValidatingDataSource.Stop();
        try (var admitted = stop.admit(); var cancelled = stop.admit()) {
            assertEquals(2, stop.pending());
            stop.releaseFailed();
            stop.releaseFailed();
            assertThrows(SQLException.class, stop::admit);
            cancelled.close();
            assertThrows(IllegalStateException.class, cancelled::delegate);
            admitted.delegate();
            assertThrows(IllegalStateException.class, admitted::delegate);
            assertEquals(1, stop.pending());
        }
        assertEquals(0, stop.pending());
        assertThrows(SQLException.class, stop::admit);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "commit", "before", "during", "after", "restore", "discard", "rollback", "unknown", "rollbackUnknown"
    })
    void callerReceivesOutcomeSeparatelyFromInfrastructure(String scenario) throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.next()).thenAnswer(new org.mockito.stubbing.Answer<Boolean>() {
            private boolean next;
            @Override public Boolean answer(org.mockito.invocation.InvocationOnMock ignored) {
                next = !next;
                return next;
            }
        });
        var stop = new ValidatingDataSource.Stop();
        var calls = new AtomicInteger();
        if (scenario.equals("during") || scenario.equals("discard")) {
            doAnswer(ignored -> {
                assertEquals(1, stop.pending());
                stop.releaseFailed();
                return null;
            }).when(f.connection).commit();
        }
        if (scenario.equals("discard")) {
            doThrow(new SQLException("fixture-private")).when(f.connection).close();
        }
        if (scenario.equals("restore") || scenario.equals("rollback")) {
            doThrow(new SQLException("fixture-private")).when(f.connection).setAutoCommit(true);
        }
        if (scenario.equals("unknown")) doThrow(new SQLException("fixture-private")).when(f.connection).commit();
        if (scenario.equals("rollbackUnknown")) doThrow(new SQLException("fixture-private")).when(f.connection).rollback();
        try (var source = restricted(f, connection -> { }, stop)) {
            java.util.function.Function<Connection, Integer> work = loan -> {
                calls.incrementAndGet();
                if (scenario.equals("before")) stop.releaseFailed();
                if (scenario.startsWith("rollback")) throw new IllegalStateException("fixture requests rollback");
                if (scenario.equals("after")) {
                    org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                            new org.springframework.transaction.support.TransactionSynchronization() {
                                @Override public void afterCommit() {
                                    stop.releaseFailed();
                                    throw new IllegalStateException("fixture-private");
                                }
                            });
                }
                return 7;
            };
            if (scenario.equals("commit")) {
                assertEquals(7, source.inTransaction(work));
            } else {
                var result = assertThrows(ValidatingDataSource.TransactionFailure.class, () -> source.inTransaction(work));
                var expected = switch (scenario) {
                    case "before", "rollback" -> ValidatingDataSource.Outcome.ROLLED_BACK;
                    case "unknown", "rollbackUnknown" -> ValidatingDataSource.Outcome.UNKNOWN;
                    default -> ValidatingDataSource.Outcome.COMMITTED;
                };
                assertEquals(expected, result.outcome());
                assertTrue(result.infrastructure().contains(ValidatingDataSource.Infrastructure.DISCARDED));
                if (scenario.equals("discard")) {
                    assertTrue(result.infrastructure().contains(ValidatingDataSource.Infrastructure.STOPPED));
                    assertTrue(result.infrastructure().contains(ValidatingDataSource.Infrastructure.END_UNCONFIRMED));
                }
                if (scenario.equals("after")) {
                    assertTrue(result.infrastructure().contains(ValidatingDataSource.Infrastructure.SPRING_COMPLETION_FAILED));
                }
                if (scenario.equals("restore") || scenario.equals("rollback")) {
                    assertTrue(result.infrastructure().contains(ValidatingDataSource.Infrastructure.RESTORE_FAILED));
                }
                assertNull(result.getCause());
            }
        }
        boolean rollback = scenario.equals("before") || scenario.startsWith("rollback");
        verify(f.connection, times(rollback ? 0 : 1)).commit();
        verify(f.connection, times(rollback ? 1 : 0)).rollback();
        assertEquals(1, calls.get());
        assertEquals(0, stop.pending());
    }

    @Test
    @org.junit.jupiter.api.Timeout(15)
    void runningSqlKeepsItsPermitWhileStopRejectsOtherOperations() throws Exception {
        var f = new DatabaseSessionValidatorTests.Fixture();
        var stop = new ValidatingDataSource.Stop();
        var statement = mock(java.sql.PreparedStatement.class);
        var started = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(statement);
        when(statement.executeUpdate()).thenAnswer(ignored -> {
            started.countDown();
            if (!finish.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new SQLException();
            return 1;
        });
        try (var source = restricted(f, connection -> { }, stop);
                var tasks = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var loan = source.getConnection();
            var sql = loan.prepareStatement(FAKE_SQL);
            sql.setInt(1, 1);
            var running = tasks.submit((java.util.concurrent.Callable<Integer>) sql::executeUpdate);
            try {
                assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
                tasks.submit(stop::releaseFailed).get(2, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals(1, stop.pending());
                assertThrows(SQLException.class, source::getConnection);
            } finally {
                finish.countDown();
            }
            assertEquals(1, running.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(SQLException.class, sql::executeUpdate);
            assertEquals(0, stop.pending());
            sql.close();
            assertThrows(SQLException.class, loan::close);
            verify(statement).executeUpdate();
        }
    }

    @Test
    void sqlCanExpireAfterAdmissionWhileApplyingShorterTimeout() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.next()).thenReturn(true, false, true, false);
        var stop = new ValidatingDataSource.Stop();
        var statement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(statement);
        doAnswer(ignored -> {
            assertEquals(1, stop.pending());
            springHolder().setTimeoutInMillis(-1);
            return null;
        }).when(statement).setQueryTimeout(intThat(n -> n < 5));
        try (var source = restricted(f, connection -> { }, stop)) {
            var rollback = new IllegalStateException("finish expired fixture transaction");
            assertSame(rollback, assertThrows(IllegalStateException.class, () -> source.inTransaction(10, loan -> {
                try (var sql = loan.prepareStatement(FAKE_SQL)) {
                    sql.setInt(1, 1);
                    springHolder().setTimeoutInMillis(2800);
                    assertThrows(SQLException.class, sql::executeUpdate);
                    assertEquals(0, stop.pending());
                    throw rollback;
                } catch (SQLException failure) {
                    throw new AssertionError(failure);
                }
            })));
        }
        verify(statement, never()).executeUpdate();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"8000,5", "3050,3", "2800,2", "500,0", "-1,0"})
    void springRemainingMillisAreAppliedAtExecution(long remaining, int ceiling) throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.next()).thenReturn(true, false, true, false);
        var driverStatement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(driverStatement);
        try (var source = restricted(f, connection -> { })) {
            var rollback = new IllegalStateException("finish fixture transaction");
            assertSame(rollback, assertThrows(IllegalStateException.class, () -> source.inTransaction(10, loan -> {
                try (var statement = loan.prepareStatement(FAKE_SQL)) {
                    statement.setInt(1, 1);
                    springHolder().setTimeoutInMillis(remaining);
                    if (ceiling == 0) {
                        assertThrows(SQLException.class, statement::executeUpdate);
                        verify(driverStatement, never()).executeUpdate();
                    } else {
                        statement.executeUpdate();
                        if (ceiling == 5) verify(driverStatement).setQueryTimeout(5);
                        if (ceiling < 5) {
                            var order = inOrder(driverStatement);
                            order.verify(driverStatement).setQueryTimeout(intThat(value -> value > 0 && value <= ceiling));
                            order.verify(driverStatement).executeUpdate();
                        }
                        springHolder().setTimeoutInMillis(-1);
                        assertThrows(SQLException.class, statement::executeUpdate);
                        verify(driverStatement).executeUpdate();
                    }
                    verify(driverStatement, never()).setQueryTimeout(0);
                    throw rollback;
                } catch (SQLException failure) {
                    throw new AssertionError(failure);
                }
            })));
        }
    }

    @Test
    void wrongSpringResourceCannotAuthorizeExecution() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.next()).thenReturn(true, false, true, false);
        var driverStatement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(driverStatement);
        try (var source = restricted(f, connection -> { })) {
            source.inTransaction(10, loan -> {
                var key = org.springframework.transaction.support.TransactionSynchronizationManager
                        .getResourceMap().keySet().iterator().next();
                var original = org.springframework.transaction.support.TransactionSynchronizationManager.unbindResource(key);
                var wrong = new org.springframework.jdbc.datasource.ConnectionHolder(mock(Connection.class));
                org.springframework.transaction.support.TransactionSynchronizationManager.bindResource(key, wrong);
                try (var statement = loan.prepareStatement(FAKE_SQL)) {
                    statement.setInt(1, 1);
                    assertThrows(SQLException.class, statement::executeUpdate);
                    verify(driverStatement, never()).executeUpdate();
                } catch (SQLException failure) {
                    throw new AssertionError(failure);
                } finally {
                    org.springframework.transaction.support.TransactionSynchronizationManager.unbindResource(key);
                    org.springframework.transaction.support.TransactionSynchronizationManager.bindResource(key, original);
                }
                return null;
            });
        }
    }

    @Test
    void timeoutConfigurationFailurePreventsExecution() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        var driverStatement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(driverStatement);
        doThrow(new SQLException("fake-secret")).when(driverStatement).setQueryTimeout(intThat(n -> n < 5));
        try (var source = restricted(f, connection -> { })) {
            assertThrows(IllegalStateException.class, () -> source.inTransaction(10, loan -> {
                try (var statement = loan.prepareStatement(FAKE_SQL)) {
                    statement.setInt(1, 1);
                    springHolder().setTimeoutInMillis(2800);
                    statement.executeUpdate();
                    return null;
                } catch (SQLException failure) {
                    throw new IllegalStateException(failure);
                }
            }));
        }
        verify(driverStatement, never()).executeUpdate();
        verify(f.connection).rollback();
        verify(f.connection, never()).commit();
    }

    @Test
    void sharedStopInvalidatesLoanAndPermitsManagementRollback() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        var stop = new ValidatingDataSource.Stop();
        var statement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(statement);
        var eviction = mock(Runnable.class);
        try (var source = restricted(f, connection -> eviction.run(), stop)) {
            assertThrows(RuntimeException.class, () -> source.inTransaction(loan -> {
                try (var prepared = loan.prepareStatement(FAKE_SQL)) {
                    prepared.setInt(1, 1);
                    stop.physicalCloseFailed(new DatabaseSessionValidator.Rejected(
                            DatabaseSessionValidator.Reason.INITIALIZATION_FAILED));
                    stop.releaseFailed();
                    assertThrows(SQLException.class, prepared::executeUpdate);
                    assertThrows(SQLException.class, () -> loan.prepareStatement(FAKE_SQL));
                    assertThrows(SQLException.class, source::getConnection);
                    assertThrows(SQLException.class, () -> source.inTransaction(other -> null));
                    throw new IllegalStateException("request rollback");
                } catch (SQLException failure) {
                    throw new AssertionError(failure);
                }
            }));
            assertEquals("DATABASE_PHYSICAL_CLOSE_FAILED:INITIALIZATION_FAILED",
                    assertThrows(SQLException.class, source::getConnection).getMessage());
        }
        verify(f.connection).rollback();
        verify(f.connection, never()).commit();
        verify(statement, never()).executeUpdate();
        verify(statement).close();
        verify(eviction).run();
        verify(f.connection).close();
    }

    @Test
    void acquisitionInProgressCannotReturnAfterStop() throws Exception {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        var stop = new ValidatingDataSource.Stop();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var proceed = new java.util.concurrent.CountDownLatch(1);
        try (var tasks = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
                var source = new ValidatingDataSource(() -> {
                    entered.countDown();
                    try {
                        if (!proceed.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new SQLException();
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new SQLException();
                    }
                    return fixture.connection;
                }, DatabaseSessionValidatorTests.EXPECTED, connection -> { }, () -> { }, true,
                        ApprovedJdbcOperations.APPLICATION, stop)) {
            var result = tasks.submit(() -> assertThrows(SQLException.class, source::getConnection));
            try {
                assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS));
                stop.releaseFailed();
            } finally {
                proceed.countDown();
            }
            assertEquals("DATABASE_CONNECTION_RELEASE_FAILED",
                    result.get(5, java.util.concurrent.TimeUnit.SECONDS).getMessage());
        }
        verify(fixture.connection).close();
        verify(fixture.connection, never()).createStatement();
    }

    private static org.springframework.jdbc.datasource.ConnectionHolder springHolder() {
        return org.springframework.transaction.support.TransactionSynchronizationManager.getResourceMap().values()
                .stream().filter(org.springframework.jdbc.datasource.ConnectionHolder.class::isInstance)
                .map(org.springframework.jdbc.datasource.ConnectionHolder.class::cast).findFirst().orElseThrow();
    }

    @Test
    void preparedOperationChecksExactSqlBindingsAndLoanLifetime() throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.next()).thenReturn(true, false, true, false);
        var statement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(statement);
        try (var source = restricted(f, connection -> { })) {
            var loan = source.getConnection();
            for (String sql : new String[]{"SET SESSION sql_mode = ''", "USE other", "CALL fixture()",
                    FAKE_SQL + "; SELECT 1", "/* comment */ " + FAKE_SQL, FAKE_SQL.toLowerCase(java.util.Locale.ROOT)}) {
                assertThrows(SQLException.class, () -> loan.prepareStatement(sql));
            }
            assertThrows(SQLException.class, () -> loan.prepareStatement(FAKE_SQL, 0));
            verify(f.connection, never()).prepareStatement(anyString());
            assertThrows(SQLException.class, loan::createStatement);
            assertThrows(SQLException.class, loan::getMetaData);
            var prepared = loan.prepareStatement(FAKE_SQL);
            assertSame(loan, prepared.getConnection());
            assertThrows(SQLException.class, prepared::executeUpdate);
            assertThrows(SQLException.class, () -> prepared.setInt(1, -1));
            assertThrows(SQLException.class, () -> prepared.setString(1, "1"));
            assertThrows(SQLException.class, () -> prepared.addBatch(FAKE_SQL));
            assertThrows(SQLException.class, () -> prepared.executeLargeUpdate(FAKE_SQL));
            assertThrows(SQLException.class, prepared::executeBatch);
            assertThrows(SQLException.class, () -> prepared.setQueryTimeout(0));
            assertThrows(SQLException.class, () -> prepared.setQueryTimeout(-1));
            prepared.setQueryTimeout(2);
            assertThrows(SQLException.class, () -> prepared.setQueryTimeout(3));
            assertThrows(SQLException.class, loan::commit);
            assertThrows(SQLException.class, loan::rollback);
            assertThrows(SQLException.class, () -> loan.setAutoCommit(true));
            prepared.setInt(1, 1);
            prepared.executeUpdate();
            loan.close();
            assertThrows(SQLException.class, prepared::executeUpdate);
            verify(statement).executeUpdate();
            verify(statement).setQueryTimeout(5);
            verify(statement, never()).executeLargeUpdate(anyString());
            verify(statement, never()).addBatch(anyString());
            verify(statement, never()).executeBatch();
            verify(f.connection, never()).commit();
            verify(f.connection, never()).rollback();
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"commit", "rollback", "rollbackFailure", "unknown", "restore"})
    void springControlsTransactionAndDiscardsIndeterminateConnections(String outcome) throws SQLException {
        var f = new DatabaseSessionValidatorTests.Fixture();
        when(f.rows.next()).thenReturn(true, false, true, false);
        var statement = mock(java.sql.PreparedStatement.class);
        when(f.connection.prepareStatement(FAKE_SQL)).thenReturn(statement);
        if (outcome.equals("unknown")) doThrow(new SQLException("fake-secret")).when(f.connection).commit();
        if (outcome.equals("rollbackFailure")) doThrow(new SQLException("fake-secret")).when(f.connection).rollback();
        if (outcome.equals("restore")) doThrow(new SQLException("fake-secret")).when(f.connection).setAutoCommit(true);
        Runnable eviction = mock(Runnable.class);
        try (var source = restricted(f, connection -> eviction.run())) {
            java.util.function.Function<Connection, Integer> work = loan -> {
                try (var prepared = loan.prepareStatement(FAKE_SQL)) {
                    prepared.setInt(1, 1);
                    prepared.executeUpdate();
                    prepared.setInt(1, 2);
                    if (outcome.startsWith("rollback")) throw new IllegalStateException("fake business failure");
                    prepared.executeUpdate();
                    return 1;
                } catch (SQLException failure) {
                    throw new IllegalStateException(failure);
                }
            };
            if (outcome.equals("commit")) {
                assertEquals(1, source.inTransaction(work));
            } else {
                assertThrows(Exception.class, () -> source.inTransaction(work));
            }
        }
        var order = inOrder(f.connection, statement, eviction);
        order.verify(f.connection).setAutoCommit(false);
        order.verify(statement).setInt(1, 1);
        order.verify(statement).executeUpdate();
        order.verify(statement).setInt(1, 2);
        if (outcome.startsWith("rollback")) {
            order.verify(f.connection).rollback();
            verify(f.connection, never()).commit();
        } else {
            order.verify(statement).executeUpdate();
            order.verify(f.connection).commit();
        }
        if (outcome.equals("unknown") || outcome.equals("rollbackFailure")) {
            verify(f.connection, never()).setAutoCommit(true);
        } else {
            order.verify(f.connection).setAutoCommit(true);
        }
        if (outcome.equals("unknown") || outcome.equals("restore") || outcome.equals("rollbackFailure")) {
            order.verify(eviction).run();
        }
        else verifyNoInteractions(eviction);
        order.verify(f.connection).close();
    }

    private static ValidatingDataSource restricted(DatabaseSessionValidatorTests.Fixture fixture,
            java.util.function.Consumer<Connection> evict) {
        return restricted(fixture, evict, new ValidatingDataSource.Stop());
    }

    private static ValidatingDataSource restricted(DatabaseSessionValidatorTests.Fixture fixture,
            java.util.function.Consumer<Connection> evict, ValidatingDataSource.Stop stop) {
        var rule = new ApprovedJdbcOperations.Parameter("setInt", Integer.class, value -> (int) value > 0);
        var operations = new ApprovedJdbcOperations(java.util.Map.of(FAKE_SQL, java.util.List.of(rule)));
        return new ValidatingDataSource(() -> fixture.connection, DatabaseSessionValidatorTests.EXPECTED,
                evict, () -> { }, true, operations, stop);
    }

    @Test
    void validatesEachPhysicalConnectionAndEachLoan() throws SQLException {
        var first = new DatabaseSessionValidatorTests.Fixture();
        var second = new DatabaseSessionValidatorTests.Fixture();
        for (var fixture : new DatabaseSessionValidatorTests.Fixture[]{first, second}) {
            when(fixture.rows.next()).thenReturn(true, false, true, false);
        }
        var calls = new AtomicInteger();
        try (var physical = adapter(() -> calls.getAndIncrement() == 0 ? first.connection : second.connection,
                false);
             var loans = adapter(physical::getConnection, true)) {
            assertNotSame(first.connection, loans.getConnection());
            assertNotSame(second.connection, loans.getConnection());
            verify(first.statement, times(2)).setQueryTimeout(5);
            verify(second.statement, times(2)).setQueryTimeout(5);
        }
    }

    @Test
    void evictsBeforeClosingARejectedLoanAndHidesDriverExceptions() throws SQLException {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        when(fixture.statement.executeQuery(anyString())).thenThrow(new SQLException("fake-secret"));
        Runnable eviction = mock(Runnable.class);
        try (var source = new ValidatingDataSource(() -> fixture.connection,
                DatabaseSessionValidatorTests.EXPECTED, connection -> eviction.run(), () -> { }, true)) {
            var thrown = assertThrows(SQLException.class, source::getConnection);
            assertEquals("DATABASE_CONNECTION_REJECTED", thrown.getMessage());
            assertNull(thrown.getCause());
            var order = inOrder(eviction, fixture.connection);
            order.verify(eviction).run();
            order.verify(fixture.connection).close();
        }
    }

    @Test
    void rejectsCredentialAndUnwrapBypasses() throws SQLException {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        try (var source = adapter(() -> fixture.connection, true)) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> source.getConnection("root", "fake"));
            assertThrows(SQLFeatureNotSupportedException.class, () -> source.unwrap(Object.class));
            try (var loan = source.getConnection()) {
                assertThrows(SQLFeatureNotSupportedException.class, () -> loan.unwrap(Connection.class));
                when(fixture.statement.getConnection()).thenReturn(fixture.connection);
                assertThrows(SQLFeatureNotSupportedException.class,
                        () -> loan.createStatement().getConnection().unwrap(Connection.class));
            }
            verify(fixture.connection).close();
        }
    }

    @Test
    void failedEvictionAndShutdownPermanentlyBlockNewLoans() throws SQLException {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        when(fixture.rows.getString(7)).thenReturn("0");
        doThrow(new SQLException("fake-secret")).when(fixture.connection).close();
        var opens = new AtomicInteger();
        try (var source = new ValidatingDataSource(() -> {
            opens.incrementAndGet();
            return fixture.connection;
        }, DatabaseSessionValidatorTests.EXPECTED,
                connection -> { throw new IllegalStateException("fake-secret"); },
                () -> { throw new IllegalStateException("fake-secret"); }, true)) {
            var release = assertThrows(SQLException.class, source::getConnection);
            assertEquals("DATABASE_CONNECTION_RELEASE_FAILED", release.getMessage());
            assertNull(release.getCause());
            assertEquals(0, release.getSuppressed().length);
            assertEquals("DATABASE_SOURCE_CLOSED", assertThrows(SQLException.class, source::getConnection).getMessage());
            assertEquals(1, opens.get());
            verify(fixture.connection).close();
        }
    }

    @Test
    void rejectsNullAndSanitizesAcquisitionFailure() {
        try (var absent = adapter(() -> null, false);
                var failed = adapter(() -> { throw new SQLException("fake-secret"); }, true)) {
            for (var source : new ValidatingDataSource[]{absent, failed}) {
                var error = assertThrows(SQLException.class, source::getConnection);
                assertEquals("DATABASE_CONNECTION_REJECTED", error.getMessage());
                assertNull(error.getCause());
            }
        }
    }

    @Test
    void protectsArrayAndMetadataAndAppliesOrdinaryStatementTimeout() throws SQLException {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        Array array = mock(Array.class);
        ResultSet elements = mock(ResultSet.class);
        when(array.getResultSet()).thenReturn(elements);
        when(array.getArray()).thenReturn(new Object[]{"ordinary value"});
        when(elements.getObject(1)).thenReturn(fixture.connection);
        when(fixture.connection.createArrayOf(anyString(), any())).thenReturn(array);
        when(fixture.metadata.getConnection()).thenReturn(fixture.connection);
        try (var source = adapter(() -> fixture.connection, true); var loan = source.getConnection()) {
            assertThrows(SQLFeatureNotSupportedException.class,
                    () -> loan.getMetaData().getConnection().unwrap(Connection.class));
            var guardedArray = loan.createArrayOf("VARCHAR", new Object[0]);
            assertNotSame(array, guardedArray);
            assertArrayEquals(new Object[]{"ordinary value"}, (Object[]) guardedArray.getArray());
            try (var guardedElements = guardedArray.getResultSet()) {
                var indirect = assertInstanceOf(Connection.class, guardedElements.getObject(1));
                assertThrows(SQLFeatureNotSupportedException.class, () -> indirect.unwrap(Connection.class));
            }
            guardedArray.free();
            try (var statement = loan.createStatement()) {
                verify(fixture.statement, times(2)).setQueryTimeout(5);
                assertThrows(SQLFeatureNotSupportedException.class, () -> statement.setQueryTimeout(0));
                assertThrows(SQLFeatureNotSupportedException.class, () -> statement.setQueryTimeout(6));
            }
        }
        verify(array).free();
        verify(elements).close();
        verify(fixture.connection).close();
    }

    @Test
    void protectsLobStreamsAndPreservesSafeWarningChain() throws Exception {
        var fixture = new DatabaseSessionValidatorTests.Fixture();
        var head = new java.sql.SQLWarning("fake-secret", "01000", 7);
        var tail = new java.sql.SQLWarning("fake-secret", "01001", 8);
        head.setNextWarning(tail);
        tail.setNextWarning(head);
        when(fixture.connection.getWarnings()).thenReturn(head);
        var blob = mock(java.sql.Blob.class);
        when(fixture.connection.createBlob()).thenReturn(blob);
        var input = mock(java.io.InputStream.class);
        when(blob.getBinaryStream()).thenReturn(input);
        when(input.read()).thenReturn(42).thenThrow(new java.io.IOException("fake-secret"));
        try (var source = adapter(() -> fixture.connection, true); var loan = source.getConnection()) {
            var warning = loan.getWarnings();
            assertEquals("DATABASE_JDBC_WARNING", warning.getMessage());
            assertEquals("01000", warning.getSQLState());
            assertEquals(7, warning.getErrorCode());
            assertEquals("01001", warning.getNextWarning().getSQLState());
            assertEquals(8, warning.getNextWarning().getErrorCode());
            assertNull(warning.getNextWarning().getNextWarning());
            assertNull(warning.getCause());
            var guardedBlob = loan.createBlob();
            try (var stream = guardedBlob.getBinaryStream()) {
                assertNotSame(input, stream);
                assertEquals(42, stream.read());
                var error = assertThrows(java.io.IOException.class, stream::read);
                assertEquals("DATABASE_JDBC_STREAM_FAILED", error.getMessage());
                assertNull(error.getCause());
            } finally {
                guardedBlob.free();
            }
            assertThrows(SQLFeatureNotSupportedException.class, () -> loan.setCatalog("other"));
            assertThrows(SQLFeatureNotSupportedException.class, () -> loan.setSchema("other"));
            assertThrows(SQLFeatureNotSupportedException.class,
                    () -> loan.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED));
            assertThrows(SQLFeatureNotSupportedException.class, () -> loan.setNetworkTimeout(Runnable::run, 0));
        }
        verify(input).close();
        verify(blob).free();
    }

    private static ValidatingDataSource adapter(ValidatingDataSource.Open open, boolean loan) {
        return new ValidatingDataSource(open, DatabaseSessionValidatorTests.EXPECTED,
                connection -> { }, () -> { }, loan);
    }
}
