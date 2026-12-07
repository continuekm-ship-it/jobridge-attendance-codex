package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.env.Environment;

class DatabaseConnectionFactoryTests {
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
