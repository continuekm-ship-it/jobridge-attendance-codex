package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class DatabaseSessionValidatorTests {
    @Test void cdItMigrationExpectationIsExactAndSeparateFromBusinessAccounts() throws Exception {
        var expected = DatabaseSessionValidator.cdItMigrationExpected();
        assertEquals("jobridge_attendance_cd_it", expected.schema());
        assertEquals("jobridge_cd_it_migrator@localhost", expected.account());
        var connection = org.mockito.Mockito.mock(java.sql.Connection.class);
        assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(connection, new DatabaseSessionValidator.Expected(
                        expected.version(), expected.schema(), "jobridge_cd_it_app@localhost",
                        expected.dataDirectory(), expected.sqlModes(), expected.environment())));
        org.mockito.Mockito.verify(connection, org.mockito.Mockito.never()).createStatement();
    }

    static final DatabaseSessionValidator.Expected EXPECTED = new DatabaseSessionValidator.Expected(
            "10.11.fake-MariaDB", "fake_db", "fake_app@127.0.0.1", "C:/fake/data/",
            DatabaseSessionValidator.SQL_MODES);

    static final class Fixture {
        final Connection connection = mock(Connection.class);
        final DatabaseMetaData metadata = mock(DatabaseMetaData.class);
        final Statement statement = mock(Statement.class);
        final ResultSet rows = mock(ResultSet.class);
        Fixture() throws SQLException {
            when(connection.isClosed()).thenReturn(false);
            when(connection.isValid(1)).thenReturn(true);
            when(connection.getMetaData()).thenReturn(metadata);
            when(metadata.getDatabaseProductName()).thenReturn("MariaDB");
            when(connection.getAutoCommit()).thenReturn(true);
            when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_REPEATABLE_READ);
            when(connection.createStatement()).thenReturn(statement);
            when(statement.executeQuery(anyString())).thenReturn(rows);
            when(rows.next()).thenReturn(true, false);
            String[] values = {EXPECTED.version(), "3307", EXPECTED.schema(), EXPECTED.account(),
                    EXPECTED.dataDirectory(), "InnoDB", "1", "1",
                    "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE", "REPEATABLE-READ",
                    "utf8mb4", "utf8mb4", "utf8mb4", "+09:00", "1", "2", "1", "1"};
            for (int i = 0; i < values.length; i++) { when(rows.getString(i + 1)).thenReturn(values[i]); }
        }
    }

    private static final DatabaseSessionValidator.Expected SCHOOL = new DatabaseSessionValidator.Expected(
            DatabaseEnvironment.SCHOOL_VERSION, "jobridge_attendance_test", "jobridge_test_app@localhost",
            DatabaseEnvironment.SCHOOL_DATADIR, DatabaseSessionValidator.SQL_MODES, DatabaseEnvironment.SCHOOL);

    private static Fixture schoolFixture() throws SQLException {
        var f = new Fixture();
        when(f.rows.getString(1)).thenReturn(SCHOOL.version());
        when(f.rows.getString(2)).thenReturn("3306");
        when(f.rows.getString(3)).thenReturn(SCHOOL.schema());
        when(f.rows.getString(4)).thenReturn(SCHOOL.account());
        when(f.rows.getString(5)).thenReturn("C:/xampp/mysql/data/");
        return f;
    }

    @Test
    void schoolInitializesOnlyAfterIdentityAndRechecksAllSettings() throws SQLException {
        var f = schoolFixture();
        var initialized = schoolFixture();
        // Model separate query results: the first inspection does not read these three columns.
        when(f.statement.executeQuery(anyString())).thenReturn(f.rows, initialized.rows);
        when(f.rows.getString(9)).thenReturn("NO_ZERO_DATE,NO_ZERO_IN_DATE,NO_ENGINE_SUBSTITUTION");
        when(f.rows.getString(14)).thenReturn("SYSTEM");
        when(f.rows.getString(16)).thenReturn("50");
        new DatabaseSessionValidator().initialize(f.connection, SCHOOL);
        var order = inOrder(f.statement, f.rows, initialized.rows);
        order.verify(f.statement).executeQuery(anyString());
        order.verify(f.rows).getString(5);
        order.verify(f.statement).executeUpdate(DatabaseSessionValidator.SCHOOL_TIME_ZONE_SQL);
        order.verify(f.statement).executeUpdate(DatabaseSessionValidator.SCHOOL_LOCK_SQL);
        order.verify(f.statement).executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
        order.verify(f.statement).executeQuery(anyString());
        order.verify(initialized.rows).getString(9);
        order.verify(initialized.rows).getString(14);
        order.verify(initialized.rows).getString(16);
    }

    @Test
    void schoolMismatchOrFailedInitializationNeverAdvances() throws SQLException {
        var f = schoolFixture();
        when(f.rows.getString(5)).thenReturn("C:/xampp/mysql/data/other/");
        assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().initialize(f.connection, SCHOOL));
        verify(f.statement, never()).executeUpdate(anyString());
        var g = schoolFixture();
        when(g.statement.executeUpdate(DatabaseSessionValidator.SCHOOL_LOCK_SQL)).thenThrow(new SQLException());
        assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().initialize(g.connection, SCHOOL));
        verify(g.statement, never()).executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
        verify(g.statement).executeQuery(anyString());
        var k = schoolFixture();
        when(k.rows.next()).thenReturn(true, false, true, false);
        when(k.rows.getString(16)).thenReturn("50");
        assertEquals("LOCK_TIMEOUT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().initialize(k.connection, SCHOOL)).getMessage());
    }

    @Test
    void initializesOnceBetweenTwoInspectionsAndAcceptsUnorderedModes() throws SQLException {
        var f = new Fixture();
        when(f.rows.next()).thenReturn(true, false, true, false);
        when(f.rows.getString(9)).thenReturn("NO_ZERO_IN_DATE,NO_ZERO_DATE,NO_ENGINE_SUBSTITUTION,"
                + "NO_AUTO_CREATE_USER,ERROR_FOR_DIVISION_BY_ZERO,STRICT_TRANS_TABLES");
        new DatabaseSessionValidator().initialize(f.connection, EXPECTED);
        var order = inOrder(f.statement);
        order.verify(f.statement).executeQuery(anyString());
        order.verify(f.statement).executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL);
        order.verify(f.statement).executeQuery(anyString());
    }

    @Test
    void doesNotInitializeMismatchedIdentity() throws SQLException {
        var f = new Fixture();
        when(f.rows.getString(4)).thenReturn("other@fake");
        assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().initialize(f.connection, EXPECTED));
        verify(f.statement, never()).executeUpdate(anyString());
    }

    @Test
    void stopsBeforeSecondInspectionAfterInitializationFailure() throws SQLException {
        var f = new Fixture();
        when(f.statement.executeUpdate(DatabaseSessionValidator.INITIALIZE_SQL)).thenThrow(new SQLException());
        assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().initialize(f.connection, EXPECTED));
        verify(f.statement).executeQuery(anyString());
    }

    @Test
    void acceptsExpectedFakeSessionAndReleasesQueryResources() throws SQLException {
        var f = new Fixture();
        assertDoesNotThrow(() -> new DatabaseSessionValidator().validate(f.connection, EXPECTED));
        verify(f.statement).setQueryTimeout(5);
        verify(f.rows).close();
        verify(f.statement).close();
        verify(f.connection, never()).close();
    }

    @Test
    void c05ExpectedAutocommitComesFromTheLoanAndBothObservationsMustAgree() throws SQLException {
        var f = new Fixture();
        when(f.connection.getAutoCommit()).thenReturn(false);
        when(f.rows.getString(15)).thenReturn("0");
        when(f.rows.next()).thenReturn(true, false, true, false);
        var validator = new DatabaseSessionValidator();
        validator.validateMigrationLoan(f.connection, EXPECTED, false);
        assertEquals("AUTOCOMMIT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> validator.validate(f.connection, EXPECTED)).getMessage());
        when(f.rows.getString(15)).thenReturn("1");
        when(f.rows.next()).thenReturn(true, false);
        assertEquals("AUTOCOMMIT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> validator.validateMigrationLoan(f.connection, EXPECTED, false)).getMessage());
        verify(f.connection, never()).commit();
        verify(f.connection, never()).rollback();
        verify(f.connection, never()).setAutoCommit(anyBoolean());
    }

    static Stream<Arguments> mismatches() {
        return Stream.of(
                Arguments.of(1, "wrong", "SERVER_VERSION"), Arguments.of(2, "3306", "PORT"),
                Arguments.of(3, "other", "SCHEMA"), Arguments.of(4, "root@localhost", "ACCOUNT"),
                Arguments.of(5, "other", "DATA_DIRECTORY"), Arguments.of(6, "MyISAM", "STORAGE_ENGINE"),
                Arguments.of(7, "0", "FOREIGN_KEYS"), Arguments.of(8, "0", "CHECK_CONSTRAINTS"),
                Arguments.of(9, "STRICT_TRANS_TABLES", "SQL_MODE"),
                Arguments.of(9, "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION",
                        "SQL_MODE"),
                Arguments.of(9, "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE,ANSI_QUOTES", "SQL_MODE"),
                Arguments.of(9, "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE,ALLOW_INVALID_DATES", "SQL_MODE"),
                Arguments.of(10, "READ-COMMITTED", "ISOLATION"), Arguments.of(11, "ascii", "CHARACTER_SET"),
                Arguments.of(12, "ascii", "CHARACTER_SET"), Arguments.of(13, null, "CHARACTER_SET"),
                Arguments.of(14, "SYSTEM", "TIME_ZONE"), Arguments.of(15, "0", "AUTOCOMMIT"),
                Arguments.of(16, "50", "LOCK_TIMEOUT"),
                Arguments.of(17, "0", "FOREIGN_KEYS"), Arguments.of(18, "0", "CHECK_CONSTRAINTS"));
    }

    @ParameterizedTest
    @MethodSource("mismatches")
    void rejectsSessionMismatch(int column, String value, String reason) throws SQLException {
        var f = new Fixture();
        when(f.rows.getString(column)).thenReturn(value);
        var failure = assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED));
        assertEquals(reason, failure.getMessage());
        verify(f.rows).close();
        verify(f.statement).close();
    }

    @Test
    void rejectsMissingExpectationWithoutReadingConnection() {
        var connection = mock(Connection.class);
        assertEquals("INVALID_EXPECTATION", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(connection, null)).getMessage());
        verifyNoInteractions(connection);
    }

    @Test
    void rejectsInvalidConnectionBeforeQuery() throws SQLException {
        var f = new Fixture();
        when(f.connection.isValid(1)).thenReturn(false);
        assertEquals("CONNECTION_STATE", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED)).getMessage());
        verify(f.connection, never()).createStatement();
    }

    @Test
    void rejectsWrongProductBeforeQuery() throws SQLException {
        var f = new Fixture();
        when(f.metadata.getDatabaseProductName()).thenReturn("other");
        assertEquals("DATABASE_PRODUCT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED)).getMessage());
        verify(f.connection, never()).createStatement();
    }

    @Test
    void rejectsJdbcTransactionMismatchBeforeQuery() throws SQLException {
        var f = new Fixture();
        when(f.connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_READ_COMMITTED);
        assertEquals("ISOLATION", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED)).getMessage());
        verify(f.connection, never()).createStatement();
    }

    @Test
    void rejectsJdbcAutocommitMismatchBeforeQuery() throws SQLException {
        var f = new Fixture();
        when(f.connection.getAutoCommit()).thenReturn(false);
        assertEquals("AUTOCOMMIT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED)).getMessage());
        verify(f.connection, never()).createStatement();
    }

    @Test
    void rejectsMissingRow() throws SQLException {
        var f = new Fixture();
        when(f.rows.next()).thenReturn(false);
        assertEquals("QUERY_RESULT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED)).getMessage());
    }

    @Test
    void rejectsExtraRow() throws SQLException {
        var f = new Fixture();
        when(f.rows.next()).thenReturn(true);
        assertEquals("QUERY_RESULT", assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED)).getMessage());
    }

    @Test
    void hidesSuppressedCloseExceptionOnRejectedSession() throws SQLException {
        var f = new Fixture();
        when(f.rows.getString(7)).thenReturn("0");
        doThrow(new SQLException("fake-secret")).when(f.rows).close();
        var failure = assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED));
        assertEquals("FOREIGN_KEYS", failure.getMessage());
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void hidesDriverExceptionAndCause() throws SQLException {
        var f = new Fixture();
        when(f.statement.executeQuery(anyString())).thenThrow(new SQLException("fake-secret"));
        var failure = assertThrows(DatabaseSessionValidator.Rejected.class,
                () -> new DatabaseSessionValidator().validate(f.connection, EXPECTED));
        assertEquals("INSPECTION_FAILED", failure.getMessage());
        assertNull(failure.getCause());
        verify(f.statement).close();
    }
}
