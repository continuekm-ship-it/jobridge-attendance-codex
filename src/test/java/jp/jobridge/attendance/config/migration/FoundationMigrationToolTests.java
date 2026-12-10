package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;

class FoundationMigrationToolTests {
    @Test void entryPointAlwaysRefusesBeforeReadingCredentials() {
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.main(new String[]{"migrate","dev","fake-secret"}));
        assertEquals("MIGRATION_NOT_APPROVED", error.getMessage()); assertNull(error.getCause());
    }
    @ParameterizedTest @ValueSource(strings={"migrate","validate"})
    void validModesCannotInvokeBackend(String mode) {
        for (String target : new String[]{"dev","test"}) {
            Runnable backend = mock(Runnable.class);
            assertEquals("MIGRATION_NOT_APPROVED", assertThrows(IllegalStateException.class,
                    () -> FoundationMigrationTool.execute(mode,target,backend)).getMessage());
            verifyNoInteractions(backend);
        }
    }
    @Test void invalidModeOrTargetCannotInvokeBackend() {
        Runnable backend = mock(Runnable.class);
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.execute("clean","dev",backend));
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.execute("migrate","prod",backend));
        verifyNoInteractions(backend);
    }
    @Test void internalExecutionRejectsModeAndTargetBeforeTouchingDataSource() {
        Driver driver = mock(Driver.class);
        assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.executeVerified("repair", "test", input(driver)));
        assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.executeVerified("validate", "prod", input(driver)));
        verifyNoInteractions(driver);
    }
    @Test void unusableInventoryCannotCreateAConnectionOrCallBackend() {
        Driver driver = mock(Driver.class);
        var backend = mock(FoundationMigrationTool.MigrationOperation.class);
        var failure = assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.executeVerified("migrate", "test", input(driver),
                        () -> { throw new IllegalStateException("fake-secret"); }, backend));
        assertEquals("MIGRATION_FAILED", failure.getMessage());
        assertNull(failure.getCause());
        verifyNoInteractions(driver, backend);
    }

    @Test
    @Timeout(15)
    void ownsAndClosesVerifiedMigratorSourceWhenBackendFails() throws SQLException {
        Driver driver = mock(Driver.class);
        var input = input(driver);
        Connection connection = mock(Connection.class, RETURNS_DEEP_STUBS);
        var opens = new AtomicInteger();
        when(driver.connect(eq(Target.TEST.url()), any())).thenAnswer(invocation -> {
            var properties = invocation.getArgument(1, java.util.Properties.class);
            assertEquals("jobridge_test_migrator", properties.getProperty("user"));
            if (opens.getAndIncrement() == 0) {
                return connection;
            }
            throw new SQLException("fixture has one connection");
        });
        when(connection.isValid(1)).thenReturn(true);
        var metadata = mock(java.sql.DatabaseMetaData.class);
        when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getDatabaseProductName()).thenReturn("MariaDB");
        when(connection.getAutoCommit()).thenReturn(true);
        when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_REPEATABLE_READ);
        var statement = mock(Statement.class);
        var rows = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(rows);
        var cursor = new AtomicInteger();
        when(rows.next()).thenAnswer(ignored -> cursor.getAndIncrement() % 2 == 0);
        String[] values = {input.version(), "3307", Target.TEST.schema, input.account(), input.dataDirectory(),
                "InnoDB", "1", "1", "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE",
                "REPEATABLE-READ", "utf8mb4", "utf8mb4", "utf8mb4", "+09:00", "1", "2", "1", "1"};
        for (int i = 0; i < values.length; i++) {
            when(rows.getString(i + 1)).thenReturn(values[i]);
        }
        var received = new java.util.concurrent.atomic.AtomicReference<javax.sql.DataSource>();
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.executeVerified(
                "validate", "test", input, VerifiedMigrationResourceProvider::fromApplicationArtifact,
                (mode, target, source, resources) -> {
                    assertEquals(MigrationSafetyValidator.Mode.VALIDATE, mode);
                    assertEquals(Target.TEST, target);
                    assertEquals(5, resources.getResources("V", new String[]{".sql"}).size());
                    assertDoesNotThrow(() -> verify(statement, atLeast(2)).setQueryTimeout(5));
                    received.set(source);
                    throw new IllegalStateException("fake-secret");
                }));
        assertEquals("MIGRATION_FAILED", error.getMessage());
        assertNull(error.getCause());
        assertNotNull(received.get());
        assertThrows(SQLException.class, received.get()::getConnection);
        verify(connection, atLeastOnce()).close();
    }
    private static FoundationMigrationTool.MigrationInput input(Driver driver) {
        return new FoundationMigrationTool.MigrationInput("jobridge_test_migrator", "fake-secret",
                "jobridge_test_migrator@fixture", "10.11.fixture", "C:/fixture/",
                Set.of("STRICT_TRANS_TABLES", "ERROR_FOR_DIVISION_BY_ZERO", "NO_AUTO_CREATE_USER", "NO_ENGINE_SUBSTITUTION", "NO_ZERO_DATE", "NO_ZERO_IN_DATE"), driver);
    }
    @Test void fixedConfigurationCallsOnlyApprovedSetters() {
        for (Target target : Target.values()) {
            FluentConfiguration config = mock(FluentConfiguration.class);
            FoundationMigrationTool.applyFixedSettings(config,target);
            verify(config).createSchemas(false); verify(config).cleanDisabled(true);
            verify(config).baselineOnMigrate(false); verify(config).validateOnMigrate(true);
            verify(config).failOnMissingLocations(true); verify(config).outOfOrder(false);
            verify(config).encoding(StandardCharsets.UTF_8); verify(config).detectEncoding(false);
            verify(config).locations(MigrationSafetyValidator.LOCATION);
            verify(config).defaultSchema(target.schema); verify(config).schemas(target.schema);
            verify(config).table("flyway_schema_history"); verify(config).placeholderReplacement(false);
            verify(config).skipDefaultCallbacks(true); verify(config).connectRetries(0);
            verify(config).validateMigrationNaming(true);
            verifyNoMoreInteractions(config);
        }
    }
    @Test void configurationFailureDoesNotExposeCauseOrContinue() {
        FluentConfiguration config = mock(FluentConfiguration.class);
        when(config.createSchemas(false)).thenThrow(new IllegalStateException("fake-secret"));
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.applyFixedSettings(config,Target.TEST));
        assertEquals("MIGRATION_CONFIGURATION_FAILED", error.getMessage()); assertNull(error.getCause());
        verify(config).createSchemas(false); verifyNoMoreInteractions(config);
    }
    @Test void rejectsNullConfigurationOrTarget() {
        FluentConfiguration config = mock(FluentConfiguration.class);
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.applyFixedSettings(null,Target.TEST));
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.applyFixedSettings(config,null));
        verifyNoInteractions(config);
    }
}
