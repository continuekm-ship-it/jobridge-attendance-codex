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
