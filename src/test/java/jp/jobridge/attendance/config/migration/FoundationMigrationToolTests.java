package jp.jobridge.attendance.config.migration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import jp.jobridge.attendance.config.DatabaseConnectionFactory;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;

class FoundationMigrationToolTests {
    @ParameterizedTest
    @ValueSource(strings = {"HISTORY_INDEX", "LOCK_RELEASE"})
    @Timeout(18)
    @ExtendWith(OutputCaptureExtension.class)
    void c05Rev03_realFlywayFailureDoesNotAdvance(String scenario, CapturedOutput output) throws SQLException {
        var fixture = new FlywayJdbc(scenario);
        Driver driver = mock(Driver.class);
        when(driver.connect(eq(Target.TEST.url()), any())).thenAnswer(ignored -> fixture.open());
        var stub = input(driver);
        var testInput = new FoundationMigrationTool.MigrationInput(stub.username(), stub.password(),
                "jobridge_test_migrator@localhost", "10.11.20-MariaDB", stub.dataDirectory(), stub.sqlModes(), driver);
        var backendReached = new AtomicBoolean();
        var defaultLogger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                org.slf4j.Logger.ROOT_LOGGER_NAME);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        defaultLogger.addAppender(appender);
        try {
            var failure = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.executeVerified(
                    "migrate", "test", testInput, VerifiedMigrationResourceProvider::fromApplicationArtifact,
                    (mode, target, source, resources) -> {
                        backendReached.set(true);
                        var cfg = Flyway.configure(FoundationMigrationTool.class.getClassLoader());
                        FoundationMigrationTool.applyFixedSettings(cfg, target);
                        FoundationMigrationTool.applyC05Logging(cfg);
                        cfg.resourceProvider(resources).javaMigrationClassProvider(List::of).javaMigrations()
                                .callbacks(new Callback[0]).dataSource(source);
                        var flyway = spy(cfg.load());
                        org.flywaydb.core.api.logging.LogFactory.getLog(getClass()).error(fixture.diagnostic);
                        var design = C05MigrationVerification.load(resources);
                        var run = design.new Run(new C05MigrationVerification.Backend() {
                            @Override public void requireEmpty() { }
                            @Override public int migrate() {
                                return flyway.migrate().migrationsExecuted;
                            }
                            @Override public C05MigrationVerification.Snapshot snapshot() {
                                throw new AssertionError("A failed migration must not read a snapshot");
                            }
                            @Override public void validate() { flyway.validate(); }
                        });
                        var internal = assertThrows(org.flywaydb.core.api.FlywayException.class, run::t06);
                        if ("HISTORY_INDEX".equals(scenario)) {
                            assertTrue(java.util.Arrays.stream(internal.getStackTrace()).anyMatch(frame ->
                                    frame.getClassName().contains("JdbcTableSchemaHistory")
                                    && frame.getMethodName().equals("call")), "Flyway history recheck was not reached");
                        }
                        assertThrows(C05MigrationVerification.Rejected.class, () -> run.t07(true));
                        verify(flyway).migrate();
                        verify(flyway, never()).validate();
                        assertThrows(IllegalStateException.class, () -> DatabaseConnectionFactory.requireC05MigrationHealthy(source));
                        assertThrows(SQLException.class, source::getConnection);
                    }));
            assertTrue(backendReached.get());
            assertEquals("MIGRATION_FAILED", failure.getMessage());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        } finally {
            defaultLogger.detachAppender(appender);
            appender.stop();
        }
        assertEquals(1, fixture.historyCreates.get());
        assertEquals(1, fixture.historyIndexes.get());
        assertEquals("LOCK_RELEASE".equals(scenario) ? 1 : 0, fixture.lockReleases.get());
        assertEquals(0, fixture.businessDdl.get());
        assertTrue(fixture.issuedConnections.stream().allMatch(AtomicBoolean::get));
        assertFalse(output.getOut().contains(fixture.diagnostic));
        assertFalse(output.getErr().contains(fixture.diagnostic));
        assertTrue(appender.list.stream().noneMatch(event -> event.getFormattedMessage().contains(fixture.diagnostic)
                || (event.getThrowableProxy() != null && ch.qos.logback.classic.spi.ThrowableProxyUtil
                        .asString(event.getThrowableProxy()).contains(fixture.diagnostic))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"READY", "CONNECT", "INITIALIZE", "CLOSE", "SHARED"})
    @Timeout(16)
    @ExtendWith(OutputCaptureExtension.class)
    void c05Rev04_c05PhysicalOwnershipAndSanitizedShutdown(String scenario, CapturedOutput output) throws SQLException {
        var fixture = new FlywayJdbc(scenario);
        Driver driver = mock(Driver.class);
        when(driver.connect(eq(Target.TEST.url()), any())).thenAnswer(ignored -> {
            if ("CONNECT".equals(scenario)) throw new SQLException(fixture.diagnostic);
            return fixture.open();
        });
        var stub = input(driver);
        var testInput = new FoundationMigrationTool.MigrationInput(stub.username(), stub.password(),
                "jobridge_test_migrator@localhost", "10.11.20-MariaDB", stub.dataDirectory(), stub.sqlModes(), driver);
        var reached = new AtomicBoolean();
        Runnable run = () -> FoundationMigrationTool.executeVerified("migrate", "test", testInput,
                VerifiedMigrationResourceProvider::fromApplicationArtifact, (mode, target, source, resources) -> {
                    reached.set(true);
                    try (Connection first = source.getConnection()) {
                        first.setCatalog(Target.TEST.schema);
                        if ("SHARED".equals(scenario)) {
                            try (Connection second = source.getConnection()) {
                                assertTrue(fixture.issuedConnections.size() >= 2);
                                DatabaseConnectionFactory.stopC05Migration(source);
                                assertThrows(SQLException.class, first::createStatement);
                                assertThrows(SQLException.class, second::createStatement);
                                assertThrows(SQLException.class, source::getConnection);
                            }
                        }
                    } catch (SQLException failure) {
                        throw new AssertionError("Unexpected fixture JDBC failure", failure);
                    }
                    if ("READY".equals(scenario)) {
                        assertTrue(fixture.issuedConnections.stream().noneMatch(AtomicBoolean::get));
                        DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                    }
                });
        if ("READY".equals(scenario)) {
            assertDoesNotThrow(run::run);
        } else {
            var failure = assertThrows(IllegalStateException.class, run::run);
            assertEquals("MIGRATION_FAILED", failure.getMessage());
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
        }
        if (Set.of("CONNECT", "INITIALIZE").contains(scenario)) {
            assertFalse(reached.get());
            verify(driver).connect(eq(Target.TEST.url()), any());
        } else {
            assertTrue(reached.get());
        }
        if ("CLOSE".equals(scenario)) {
            assertTrue(fixture.issuedConnections.stream().anyMatch(closed -> !closed.get()));
        } else {
            assertTrue(fixture.issuedConnections.stream().allMatch(AtomicBoolean::get));
        }
        assertFalse(output.getAll().contains(fixture.diagnostic));
    }

    private static final class FlywayJdbc {
        private final String diagnostic = "c05-test-" + java.util.UUID.randomUUID();
        private final String scenario;
        private final AtomicInteger historyCreates = new AtomicInteger();
        private final AtomicInteger historyIndexes = new AtomicInteger();
        private final AtomicInteger businessDdl = new AtomicInteger();
        private final AtomicInteger lockReleases = new AtomicInteger();
        private final List<AtomicBoolean> issuedConnections = new java.util.concurrent.CopyOnWriteArrayList<>();

        FlywayJdbc(String scenario) { this.scenario = scenario; }

        Connection open() throws SQLException {
            Connection connection = mock(Connection.class);
            var closed = new AtomicBoolean();
            issuedConnections.add(closed);
            var autoCommit = new AtomicBoolean(true);
            when(connection.isClosed()).thenAnswer(ignored -> closed.get());
            when(connection.isValid(1)).thenAnswer(ignored -> !closed.get());
            doAnswer(ignored -> {
                if ("CLOSE".equals(scenario)) throw new SQLException(diagnostic);
                closed.set(true);
                return null;
            }).when(connection).close();
            when(connection.getAutoCommit()).thenAnswer(ignored -> autoCommit.get());
            doAnswer(call -> { autoCommit.set(call.getArgument(0)); return null; }).when(connection)
                    .setAutoCommit(anyBoolean());
            when(connection.getTransactionIsolation()).thenReturn(Connection.TRANSACTION_REPEATABLE_READ);
            var metadata = mock(java.sql.DatabaseMetaData.class);
            when(connection.getMetaData()).thenReturn(metadata);
            when(metadata.getDatabaseProductName()).thenReturn("MariaDB");
            when(metadata.getDatabaseProductVersion()).thenReturn("10.11.20-MariaDB");
            when(metadata.getDatabaseMajorVersion()).thenReturn(10);
            when(metadata.getDatabaseMinorVersion()).thenReturn(11);
            when(metadata.getDriverName()).thenReturn("MariaDB Connector/J");
            when(metadata.getDriverVersion()).thenReturn("3.5.11");
            when(metadata.getURL()).thenReturn(Target.TEST.url());
            when(metadata.getTables(nullable(String.class), nullable(String.class), anyString(), nullable(String[].class)))
                    .thenAnswer(ignored -> result(historyCreates.get() > 0, historyCreates.get(), null));
            when(connection.createStatement()).thenAnswer(ignored -> {
                Statement statement = mock(Statement.class);
                when(statement.getUpdateCount()).thenReturn(-1);
                when(statement.executeQuery(anyString())).thenAnswer(call ->
                        inspection(autoCommit.get(), !"INITIALIZE".equals(scenario)));
                doAnswer(call -> executeDdl(call.getArgument(0))).when(statement).execute(anyString());
                return statement;
            });
            when(connection.prepareStatement(anyString())).thenAnswer(call -> {
                String sql = call.getArgument(0);
                PreparedStatement statement = mock(PreparedStatement.class);
                when(statement.executeQuery()).thenAnswer(ignored -> query(sql));
                when(statement.execute()).thenAnswer(ignored -> {
                    if (sql.startsWith("SELECT RELEASE_LOCK(")) {
                        lockReleases.incrementAndGet();
                        throw new SQLException(diagnostic, "HY000", 1);
                    }
                    if (sql.startsWith("SET foreign_key_checks=")) return false;
                    throw new SQLException(diagnostic);
                });
                when(statement.getResultSet()).thenAnswer(ignored -> result(true, 1, "1"));
                return statement;
            });
            return connection;
        }

        private boolean executeDdl(String text) throws SQLException {
            String sql = text.stripLeading().toUpperCase(Locale.ROOT);
            if (sql.startsWith("CREATE TABLE") && sql.contains("FLYWAY_SCHEMA_HISTORY")) {
                historyCreates.incrementAndGet();
                return false;
            }
            if (sql.startsWith("CREATE INDEX") && sql.contains("FLYWAY_SCHEMA_HISTORY")) {
                historyIndexes.incrementAndGet();
                if ("HISTORY_INDEX".equals(scenario)) throw new SQLException(diagnostic, "42000", 1142);
                return false;
            }
            businessDdl.incrementAndGet();
            throw new SQLException(diagnostic);
        }

        private ResultSet query(String text) throws SQLException {
            String sql = text.strip().toUpperCase(Locale.ROOT);
            if (sql.equals("SELECT DATABASE()")) return result(true, 0, Target.TEST.schema);
            if (sql.equals("SELECT VERSION()")) return result(true, 0, "10.11.20-MariaDB");
            if (sql.equals("SELECT SUBSTRING_INDEX(USER(),'@',1)")) return result(true, 0, Target.TEST.user);
            if (sql.equals("SELECT @@FOREIGN_KEY_CHECKS")) return result(true, 1, "1");
            if (sql.equals("SELECT @@SQL_SAFE_UPDATES") || sql.equals("SELECT @@GLOBAL.WSREP_ON")
                    || sql.startsWith("SELECT SUM(FOUND)")) return result(true, 0, "0");
            if (sql.startsWith("SELECT COUNT(1) FROM INFORMATION_SCHEMA.SCHEMATA")
                    || sql.equals("SELECT GET_LOCK(?,10)")) return result(true, 1, "1");
            if (sql.startsWith("SELECT EVENT_NAME FROM INFORMATION_SCHEMA.EVENTS")
                    || sql.startsWith("SELECT VARIABLE_NAME FROM INFORMATION_SCHEMA.USER_VARIABLES")
                    || sql.startsWith("SHOW DATABASES LIKE")) return result(false, 0, null);
            throw new SQLException(diagnostic);
        }

        private static ResultSet inspection(boolean autoCommit, boolean foreignKeys) throws SQLException {
            ResultSet rows = mock(ResultSet.class);
            when(rows.next()).thenReturn(true, false);
            String[] fields = {"10.11.20-MariaDB", "3307", Target.TEST.schema,
                    "jobridge_test_migrator@localhost", "C:/fixture/", "InnoDB", foreignKeys ? "1" : "0", "1",
                    "STRICT_TRANS_TABLES,ERROR_FOR_DIVISION_BY_ZERO,NO_AUTO_CREATE_USER,NO_ENGINE_SUBSTITUTION,NO_ZERO_DATE,NO_ZERO_IN_DATE",
                    "REPEATABLE-READ", "utf8mb4", "utf8mb4", "utf8mb4", "+09:00", autoCommit ? "1" : "0", "2", "1", "1"};
            when(rows.getString(anyInt())).thenAnswer(call -> fields[call.<Integer>getArgument(0) - 1]);
            return rows;
        }

        private static ResultSet result(boolean found, int number, String string) throws SQLException {
            ResultSet row = mock(ResultSet.class);
            when(row.next()).thenReturn(found, false);
            when(row.getInt(1)).thenReturn(number);
            when(row.getBoolean(1)).thenReturn(number != 0);
            when(row.getString(1)).thenReturn(string);
            return row;
        }
    }

    @Test void entryPointRefusesLegacyDevArgumentsBeforeReadingCredentials() {
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.main(new String[]{"migrate","dev","fake-secret"}));
        assertEquals("MIGRATION_NOT_APPROVED", error.getMessage()); assertNull(error.getCause());
    }
    @Test void fixedEntryDoesNotAcceptAnExplicitDatabaseUrl() {
        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.main(
                new String[]{"--c05-t06", "--target=test", "jdbc:mariadb://fixture"}));
        assertEquals("MIGRATION_NOT_APPROVED", error.getMessage());
        assertNull(error.getCause());
    }
    @ParameterizedTest
    @ValueSource(strings = {"NO_CONSOLE", "NON_TERMINAL", "NO_APPROVAL", "NO_PREPARATION"})
    void c05Entry04_validArgumentsRequireConsoleApprovalAndPreparation(String missing) {
        FoundationMigrationTool.Terminal terminal = mock();
        var operation = mock(FoundationMigrationTool.EntryOperation.class);
        var preparationCalls = new AtomicInteger();
        if ("NO_APPROVAL".equals(missing) || "NO_PREPARATION".equals(missing)) {
            when(terminal.isTerminal()).thenReturn(true);
            when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "C:\\fixture\\",
                    "NO_APPROVAL".equals(missing) ? null : "APPROVE C05 T06 BKP-C05-PRE");
        }

        var error = assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.runEntry(
                new String[]{"--c05-t06", "--target=test"}, "NO_CONSOLE".equals(missing) ? null : terminal,
                () -> {
                    preparationCalls.incrementAndGet();
                    return null;
                }, operation));
        assertEquals(switch (missing) {
            case "NO_APPROVAL" -> "C05_T06_NOT_APPROVED";
            case "NO_PREPARATION" -> "C05_ENTRY_PREPARATION";
            default -> "C05_CONSOLE_REQUIRED";
        }, error.getMessage());
        assertNull(error.getCause());
        assertEquals("NO_PREPARATION".equals(missing) ? 1 : 0, preparationCalls.get());
        verify(terminal, never()).password();
        if ("NO_CONSOLE".equals(missing) || "NON_TERMINAL".equals(missing)) {
            verify(terminal, never()).line(anyString());
        }
        verifyNoInteractions(operation);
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
