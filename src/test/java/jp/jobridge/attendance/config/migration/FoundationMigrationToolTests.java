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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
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
    @Test void genericMigrationApiKeepsCdItTargetClosed() {
        var input = new FoundationMigrationTool.MigrationInput("jobridge_cd_it_migrator", "fake-secret",
                "jobridge_cd_it_migrator@localhost", "10.11.20-MariaDB", "C:\\dev\\codex\\mariadb-isolated\\data\\",
                Set.of(), mock(Driver.class));
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.executeVerified("migrate", "cd_it",
                input, () -> { throw new AssertionError("inventory must not load"); },
                (mode, target, source, resources) -> fail("backend must not run")));
    }

    private static final String[] CD_ARGS = {"--c05-cd-it", "--target=cd_it", "--environment=home"};

    @Test void cdItOrdinaryMainIsFixedClosed() {
        assertEquals("CD_IT_ENTRY_VERIFICATION_PENDING", assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.main(CD_ARGS)).getMessage());
    }

    @Test void cdItTerminalRejectsWrongTargetAndUnapprovedBeforePreparation() {
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "C:/fixture/", "no");
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.runCdItEntry(CD_ARGS, terminal,
                () -> { throw new AssertionError(); }, (a,b,c,d) -> { throw new AssertionError(); }));
        verify(terminal, never()).password();
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.runCdItEntry(
                new String[]{"--c05-cd-it", "--target=cd_it", "--environment=school"}, terminal,
                () -> { throw new AssertionError(); }, (a,b,c,d) -> { throw new AssertionError(); }));
    }

    @Test void cdItTerminalPassesOnlyFixedExpectationAndErasesPassword() {
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "C:\\dev\\codex\\mariadb-isolated\\data\\",
                "APPROVE HOME CD_IT T06 EMPTY EXCLUSIVE PRESERVED");
        char[] password = "fixture-only".toCharArray();
        when(terminal.password()).thenReturn(password);
        var driver = mock(Driver.class);
        var result = FoundationMigrationTool.runCdItEntry(CD_ARGS, terminal,
                () -> new FoundationMigrationTool.EntryPreparation(null, null, driver), (expectation, supplied, prepared, io) -> {
                    assertEquals(jp.jobridge.attendance.config.DatabaseEnvironment.HOME, expectation.environment());
                    assertFalse(expectation.resume());
                    assertEquals("10.11.20-MariaDB", expectation.version());
                    assertSame(password, supplied);
                    assertSame(driver, prepared.driver());
                    return new FoundationMigrationTool.EntryResult(6, null);
                });
        assertEquals(new FoundationMigrationTool.EntryResult(6, null), result);
        assertArrayEquals(new char[password.length], password);
        verifyNoInteractions(driver);
    }

    @Test @Timeout(25)
    void cdItPrivateBackendRunsT06AndT07OnlyWithFakeJdbc() throws Exception {
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verifier = C05MigrationVerification.load(resources, Target.CD_IT);
        var fixture = new FlywayJdbc("CD_IT_T06_T07", C05MigrationVerificationTests.fixture(verifier));
        var driver = mock(Driver.class);
        when(driver.connect(eq(Target.CD_IT.url()), any())).thenAnswer(ignored -> fixture.open());
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "C:\\dev\\codex\\mariadb-isolated\\data\\",
                "APPROVE HOME CD_IT T06 EMPTY EXCLUSIVE PRESERVED", "APPROVE HOME CD_IT T07");
        char[] password = "fixture-only".toCharArray();
        when(terminal.password()).thenReturn(password);
        // Test only: no activation switch is modified and the only driver is Mockito's fake.
        var backend = FoundationMigrationTool.class.getDeclaredMethod("runC05",
                FoundationMigrationTool.ServerExpectation.class, char[].class,
                FoundationMigrationTool.EntryPreparation.class, FoundationMigrationTool.Terminal.class, Target.class);
        backend.setAccessible(true);
        var result = FoundationMigrationTool.runCdItEntry(CD_ARGS, terminal,
                () -> new FoundationMigrationTool.EntryPreparation(resources, verifier, driver), (a,b,c,d) -> {
                    try { return (FoundationMigrationTool.EntryResult) backend.invoke(null, a,b,c,d,Target.CD_IT); }
                    catch (java.lang.reflect.InvocationTargetException failure) {
                        if (failure.getCause() instanceof RuntimeException cause) throw cause;
                        throw new AssertionError(failure.getCause());
                    } catch (ReflectiveOperationException failure) { throw new AssertionError(failure); }
                });
        assertEquals(new FoundationMigrationTool.EntryResult(6, 0), result);
        assertArrayEquals(new char[password.length], password);
        assertEquals(1, fixture.emptyReads.get());
        assertEquals(3, fixture.snapshotReads.get());
        assertEquals(1, fixture.historyCreates.get());
        assertEquals(1, fixture.historyIndexes.get());
        assertEquals(15, fixture.businessDdl.get());
        assertEquals(6, fixture.history.size());
        assertTrue(fixture.history.stream().allMatch(h -> Target.CD_IT.user.equals(h.installedBy())));
        assertTrue(fixture.explicitValidateReads.get() > 0);
        assertFalse(fixture.issuedConnections.isEmpty());
        assertTrue(fixture.issuedConnections.stream().allMatch(AtomicBoolean::get));
        verify(driver, atLeastOnce()).connect(eq(Target.CD_IT.url()), any());
        verify(driver, never()).connect(eq(Target.TEST.url()), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"OK", "NO_T07", "BAD_HISTORY"})
    @Timeout(25)
    void schoolResumeThroughRealFlywayWithExistingFixture(String scenario) throws SQLException {
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verifier = C05MigrationVerification.load(resources);
        var fixture = new FlywayJdbc("SCHOOL_RESUME_" + scenario, C05MigrationVerificationTests.fixture(verifier));
        var driver = mock(Driver.class);
        String url = jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL.url("test");
        when(driver.connect(eq(url), any())).thenAnswer(ignored -> fixture.open());
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.4.32-MariaDB", "C:/xampp/mysql/data/",
                "APPROVE SCHOOL C05 RESUME EXISTING FIVE PRESERVED", "NO_T07".equals(scenario) ? "" : "APPROVE SCHOOL C05 T07");
        var password = "fixture-only".toCharArray();
        when(terminal.password()).thenReturn(password);
        java.util.function.Supplier<FoundationMigrationTool.EntryResult> run = () -> FoundationMigrationTool.runEntry(
                new String[]{"--c05-resume", "--target=test", "--environment=school"}, terminal,
                () -> new FoundationMigrationTool.EntryPreparation(resources, verifier, driver));
        if ("BAD_HISTORY".equals(scenario)) assertThrows(IllegalStateException.class, run::get);
        else assertEquals(new FoundationMigrationTool.EntryResult(0, "NO_T07".equals(scenario) ? null : 0), run.get());
        assertArrayEquals(new char[password.length], password);
        assertEquals(0, fixture.emptyReads.get());
        assertEquals(0, fixture.historyCreates.get());
        assertEquals(0, fixture.historyIndexes.get());
        assertEquals(0, fixture.businessDdl.get());
        assertEquals(6, fixture.history.size());
        assertEquals("OK".equals(scenario) ? 3 : 1, fixture.snapshotReads.get());
        if ("OK".equals(scenario)) assertTrue(fixture.explicitValidateReads.get() > 0);
        else assertEquals(0, fixture.lockReleases.get());
        assertTrue(fixture.issuedConnections.stream().allMatch(AtomicBoolean::get));
        verify(driver, never()).connect(eq(Target.TEST.url()), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"HOME", "DEV", "EXTRA", "BAD_VERSION", "BAD_DIRECTORY", "OLD_APPROVAL", "NO_APPROVAL"})
    void schoolResumeRejectsBeforeCredentialOrConnection(String scenario) {
        String[] args = switch (scenario) {
            case "HOME" -> new String[]{"--c05-resume", "--target=test"};
            case "DEV" -> new String[]{"--c05-resume", "--target=dev", "--environment=school"};
            case "EXTRA" -> new String[]{"--c05-resume", "--target=test", "--environment=school", "extra"};
            default -> new String[]{"--c05-resume", "--target=test", "--environment=school"};
        };
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("BAD_VERSION".equals(scenario) ? "10.11.20-MariaDB" : "10.4.32-MariaDB",
                "BAD_DIRECTORY".equals(scenario) ? "C:/wrong/" : "C:/xampp/mysql/data/",
                "OLD_APPROVAL".equals(scenario) ? "APPROVE SCHOOL C05 T06 EMPTY TEST PRESERVED" : "");
        assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.runEntry(args, terminal,
                () -> { throw new AssertionError("preparation reached"); }));
        verify(terminal, never()).password();
    }

    @ParameterizedTest
    @ValueSource(strings = {"OK", "PENDING", "UNEXPECTED_STATE", "MISSING", "VALIDATE_FAIL"})
    void resumeRequiresExactSuccessfulFlywayInventoryBeforeMigrate(String scenario) {
        Flyway flyway = mock(Flyway.class);
        var info = mock(org.flywaydb.core.api.MigrationInfoService.class);
        var entry = mock(org.flywaydb.core.api.MigrationInfo.class);
        when(entry.getState()).thenReturn("UNEXPECTED_STATE".equals(scenario)
                ? org.flywaydb.core.api.MigrationState.FUTURE_SUCCESS : org.flywaydb.core.api.MigrationState.SUCCESS);
        var all = new org.flywaydb.core.api.MigrationInfo["MISSING".equals(scenario) ? 5 : 6];
        java.util.Arrays.fill(all, entry);
        when(flyway.info()).thenReturn(info);
        when(info.all()).thenReturn(all);
        when(info.pending()).thenReturn("PENDING".equals(scenario)
                ? new org.flywaydb.core.api.MigrationInfo[]{entry} : new org.flywaydb.core.api.MigrationInfo[0]);
        if ("VALIDATE_FAIL".equals(scenario)) doThrow(new IllegalStateException("validation")).when(flyway).validate();
        if ("OK".equals(scenario)) assertDoesNotThrow(() -> FoundationMigrationTool.requireNoPending(flyway));
        else assertThrows(IllegalStateException.class, () -> FoundationMigrationTool.requireNoPending(flyway));
        verify(flyway).validate();
        verify(flyway, never()).migrate();
        if ("VALIDATE_FAIL".equals(scenario)) verify(flyway, never()).info();
    }

    @org.junit.jupiter.api.Test
    void schoolMigrationEntryIsExplicitAndUsesSchoolContract() {
        String[] args = {"--c05-t06", "--target=test", "--environment=school"};
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.4.32-MariaDB", "C:/xampp/mysql/data/",
                "APPROVE SCHOOL C05 T06 EMPTY TEST PRESERVED");
        char[] password = "fixture-only".toCharArray();
        when(terminal.password()).thenReturn(password);
        var result = FoundationMigrationTool.runEntry(args, terminal,
                () -> new FoundationMigrationTool.EntryPreparation(null, null, mock(Driver.class)),
                (expectation, secret, prepared, console) -> {
                    assertEquals(jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL, expectation.environment());
                    assertEquals("10.4.32-MariaDB", expectation.version());
                    return new FoundationMigrationTool.EntryResult(6, null);
                });
        assertEquals(6, result.firstApplied());
        assertArrayEquals(new char[password.length], password);
        var env = jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL;
        assertDoesNotThrow(() -> MigrationSafetyValidator.checkInput(Target.TEST, env.url("test"), Target.TEST.user,
                "fixture-only", env));
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(Target.DEV,
                env.url("dev"), Target.DEV.user, "fixture-only", env));
        assertThrows(IllegalStateException.class, () -> MigrationSafetyValidator.checkInput(Target.TEST,
                Target.TEST.url(), Target.TEST.user, "fixture-only", env));
    }

    @org.junit.jupiter.api.Test
    void schoolMigrationRejectsHomeConfirmationBeforePreparingResources() {
        String[] args = {"--c05-t06", "--target=test", "--environment=school"};
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.4.32-MariaDB", "C:/xampp/mysql/data/",
                "APPROVE C05 T06 BKP-C05-PRE");
        assertEquals("C05_T06_NOT_APPROVED", assertThrows(IllegalStateException.class,
                () -> FoundationMigrationTool.runEntry(args, terminal, () -> { throw new AssertionError(); })).getMessage());
        verify(terminal, never()).password();
    }

    @ParameterizedTest
    @ValueSource(strings = {"T06_ONLY", "T06_T07", "WARNING_CHAIN", "WSREP_ABSENT", "SCHOOL_T06_T07"})
    @Timeout(25)
    @ExtendWith(OutputCaptureExtension.class)
    void realC05EntryMigratesAndValidatesWithFakeJdbc(String scenario, CapturedOutput output) throws SQLException {
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verifier = C05MigrationVerification.load(resources);
        var fixture = new FlywayJdbc(scenario, C05MigrationVerificationTests.fixture(verifier));
        var driver = mock(Driver.class);
        boolean school = "SCHOOL_T06_T07".equals(scenario);
        String url = school ? jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL.url("test") : Target.TEST.url();
        when(driver.connect(eq(url), any())).thenAnswer(ignored -> fixture.open());
        var password = "fixture-only".toCharArray();
        boolean approveT07 = !"T06_ONLY".equals(scenario);
        FoundationMigrationTool.EntryResult result;
        if (school) {
            var terminal = mock(FoundationMigrationTool.Terminal.class);
            when(terminal.isTerminal()).thenReturn(true);
            when(terminal.line(anyString())).thenReturn("10.4.32-MariaDB", "C:/xampp/mysql/data/",
                    "APPROVE SCHOOL C05 T06 EMPTY TEST PRESERVED", "APPROVE SCHOOL C05 T07");
            when(terminal.password()).thenReturn(password);
            result = FoundationMigrationTool.runEntry(new String[]{"--c05-t06", "--target=test", "--environment=school"},
                    terminal, () -> new FoundationMigrationTool.EntryPreparation(resources, verifier, driver));
            verify(driver, atLeastOnce()).connect(eq(url), any());
            verify(driver, never()).connect(eq(Target.TEST.url()), any());
        } else {
            var terminal = approvedTerminal(password, approveT07);
            result = runC05Entry(terminal, resources, verifier, driver);
        }

        assertEquals(new FoundationMigrationTool.EntryResult(6, approveT07 ? 0 : null), result);
        assertArrayEquals(new char[password.length], password);
        assertEquals(1, fixture.emptyReads.get());
        assertEquals(approveT07 ? 3 : 1, fixture.snapshotReads.get());
        assertEquals(1, fixture.historyCreates.get());
        assertEquals(1, fixture.historyIndexes.get());
        assertEquals(15, fixture.businessDdl.get());
        assertEquals(verifier.businessTables().stream().map(C05MigrationVerification.Table::name)
                .collect(Collectors.toSet()), fixture.businessTables);
        assertEquals(6, fixture.history.size());
        assertEquals(approveT07, fixture.explicitValidateReads.get() > 0);
        assertTrue(fixture.lockReleases.get() > 0);
        assertTrue(fixture.wsrepLookupReads.get() > 0);
        assertEquals(0, fixture.wsrepDirectReads.get());
        assertFalse(fixture.issuedConnections.isEmpty());
        assertTrue(fixture.issuedConnections.stream().allMatch(AtomicBoolean::get));
        if ("WARNING_CHAIN".equals(scenario)) {
            assertEquals(1, fixture.warningReads.get());
            assertTrue(fixture.moreResultsReads.get() > 0);
        }
        assertFalse(output.getAll().contains(fixture.diagnostic));
        assertFalse(output.getAll().contains("Failed to set login timeout"));
        assertFalse(output.getAll().contains("Timed-out waiting for add connection executor"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"WSREP_ON", "WSREP_INVALID", "WSREP_NULL", "WSREP_DUPLICATE_ROWS",
            "WSREP_NO_RESULT_ROW", "WSREP_READ_ERROR", "OTHER_UNKNOWN_VARIABLE"})
    @ExtendWith(OutputCaptureExtension.class)
    void wsrepFailuresStopBeforeMigration(String scenario, CapturedOutput output) throws SQLException {
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verifier = C05MigrationVerification.load(resources);
        var fixture = new FlywayJdbc(scenario, C05MigrationVerificationTests.fixture(verifier));
        var driver = mock(Driver.class);
        when(driver.connect(eq(Target.TEST.url()), any())).thenAnswer(ignored -> fixture.open());
        var terminal = approvedTerminal(fixture.diagnostic.toCharArray(), true);
        var failure = assertThrows(IllegalStateException.class, () -> runC05Entry(terminal, resources, verifier, driver));
        String first = switch (scenario) {
            case "WSREP_ON" -> "kind=CONTROL jdbc=RESULT_READ sql=WSREP_CHECK reason=WSREP_ON";
            case "WSREP_INVALID" -> "kind=CONTROL jdbc=RESULT_READ sql=WSREP_CHECK reason=WSREP_VALUE";
            case "WSREP_NULL", "WSREP_DUPLICATE_ROWS" -> "kind=CONTROL jdbc=RESULT_READ sql=WSREP_CHECK reason=WSREP_RESULT";
            case "WSREP_NO_RESULT_ROW" -> "kind=CONTROL jdbc=RESULT_NEXT sql=WSREP_CHECK reason=WSREP_RESULT";
            case "WSREP_READ_ERROR" -> "kind=DRIVER_SQL jdbc=EXECUTE_QUERY sql=WSREP_CHECK"
                    + " reason=DRIVER_EXCEPTION state=HY000 vendor=1193";
            case "OTHER_UNKNOWN_VARIABLE" -> "kind=DRIVER_SQL jdbc=EXECUTE_QUERY sql=SESSION_CHECK"
                    + " reason=DRIVER_EXCEPTION state=HY000 vendor=1193";
            default -> throw new AssertionError(scenario);
        };
        assertEquals("C05_T06_MIGRATE C05_FIRST phase=LOAN_JDBC " + first, failure.getMessage());
        assertEquals(0, fixture.wsrepDirectReads.get());
        assertEquals(1, fixture.wsrepLookupReads.get());
        assertEquals(0, fixture.historyCreates.get());
        assertEquals(0, fixture.businessDdl.get());
        assertNull(failure.getCause());
        assertFalse(output.getAll().contains(fixture.diagnostic));
        verify(terminal, times(3)).line(anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FIRST_LOAN", "INITIALIZE", "PRECHECK", "PRECHECK_AND_CLOSE", "HISTORY_INDEX",
            "HISTORY_LOCK", "LOCK_REJECT", "VALIDATE", "LIBRARY_VALIDATE", "CLOSE"})
    @Timeout(25)
    @ExtendWith(OutputCaptureExtension.class)
    void realC05EntryReportsPhaseAndKeepsShutdownSeparate(String scenario, CapturedOutput output) throws SQLException {
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verifier = C05MigrationVerification.load(resources);
        var fixture = new FlywayJdbc(scenario, C05MigrationVerificationTests.fixture(verifier));
        var driver = mock(Driver.class);
        when(driver.connect(eq(Target.TEST.url()), any())).thenAnswer(ignored -> {
            if ("FIRST_LOAN".equals(scenario)) throw new SQLException(fixture.diagnostic, "08001", 1045);
            return fixture.open();
        });
        var password = fixture.diagnostic.toCharArray();
        var terminal = approvedTerminal(password, true);

        var failure = assertThrows(IllegalStateException.class, () -> runC05Entry(terminal, resources, verifier, driver));
        String code = failure.getMessage();
        if ("CLOSE".equals(scenario)) {
            assertTrue(code.matches("C05_SOURCE_SHUTDOWN C05_FIRST phase=(RETURN|SHUTDOWN)"
                    + " kind=DRIVER_SQL jdbc=CLOSE sql=NONE reason=DRIVER_EXCEPTION vendor=0"), code);
        } else {
            assertEquals(switch (scenario) {
                case "FIRST_LOAN" -> "C05_INITIAL_LOAN C05_FIRST phase=PHYSICAL_CONNECT kind=DRIVER_SQL"
                        + " jdbc=CONNECT sql=NONE reason=DRIVER_EXCEPTION state=08001 vendor=1045";
                case "INITIALIZE" -> "C05_INITIAL_LOAN C05_FIRST phase=PHYSICAL_INITIALIZE kind=CONTROL"
                        + " jdbc=RESULT_READ sql=SESSION_CHECK reason=FOREIGN_KEYS";
                case "PRECHECK", "PRECHECK_AND_CLOSE" -> "C05_T06_SCHEMA_READ C05_FIRST phase=LOAN_JDBC"
                        + " kind=DRIVER_SQL jdbc=EXECUTE_QUERY sql=SCHEMA_METADATA reason=DRIVER_EXCEPTION vendor=0"
                        + ("PRECHECK_AND_CLOSE".equals(scenario) ? " C05_SOURCE_SHUTDOWN" : "");
                case "HISTORY_INDEX" -> "C05_T06_MIGRATE C05_FIRST phase=LOAN_JDBC kind=DRIVER_SQL"
                        + " jdbc=EXECUTE sql=HISTORY_INDEX reason=DRIVER_EXCEPTION state=42000 vendor=1142";
                case "HISTORY_LOCK" -> "C05_T06_MIGRATE C05_FIRST phase=LOAN_JDBC kind=DRIVER_SQL"
                        + " jdbc=EXECUTE sql=HISTORY_LOCK reason=DRIVER_EXCEPTION vendor=1142";
                case "LOCK_REJECT" -> "C05_T06_MIGRATE C05_FIRST phase=LOAN_JDBC kind=CONTROL"
                        + " jdbc=RESULT_READ sql=NAMED_LOCK_ACQUIRE reason=LOCK_RESULT";
                case "VALIDATE" -> "C05_T07_VALIDATE C05_FIRST phase=LOAN_JDBC kind=DRIVER_SQL"
                        + " jdbc=EXECUTE_QUERY sql=HISTORY_READ reason=DRIVER_EXCEPTION vendor=0";
                case "LIBRARY_VALIDATE" -> "C05_T07_VALIDATE C05_FIRST phase=FLYWAY kind=LIBRARY_INTERNAL"
                        + " jdbc=OTHER sql=NONE reason=CALLBACK_FAILED";
                default -> throw new AssertionError(scenario);
            }, code);
        }
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
        assertArrayEquals(new char[password.length], password);
        assertFalse(code.contains(fixture.diagnostic));
        assertFalse(output.getAll().contains(fixture.diagnostic));
        if (Set.of("FIRST_LOAN", "INITIALIZE", "PRECHECK", "PRECHECK_AND_CLOSE", "HISTORY_INDEX",
                "HISTORY_LOCK", "LOCK_REJECT").contains(scenario)) {
            verify(terminal, times(3)).line(anyString());
            assertEquals("HISTORY_LOCK".equals(scenario) ? 3 : 0, fixture.businessDdl.get());
            assertEquals(0, fixture.snapshotReads.get());
            assertEquals(0, fixture.history.size());
        }
    }

    private static FoundationMigrationTool.Terminal approvedTerminal(char[] password, boolean approveT07) {
        var terminal = mock(FoundationMigrationTool.Terminal.class);
        when(terminal.isTerminal()).thenReturn(true);
        when(terminal.line(anyString())).thenReturn("10.11.20-MariaDB", "C:/fixture/",
                "APPROVE C05 T06 BKP-C05-PRE", approveT07 ? "APPROVE C05 T07" : "");
        when(terminal.password()).thenReturn(password);
        return terminal;
    }

    private static FoundationMigrationTool.EntryResult runC05Entry(FoundationMigrationTool.Terminal terminal,
            VerifiedMigrationResourceProvider resources, C05MigrationVerification verifier, Driver driver) {
        return FoundationMigrationTool.runEntry(new String[]{"--c05-t06", "--target=test"}, terminal,
                () -> new FoundationMigrationTool.EntryPreparation(resources, verifier, driver));
    }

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

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @Timeout(15)
    void c05RefillDuringShutdownDistinguishesCancellationFromDriverFailure(boolean driverFails) throws SQLException {
        var fixture = new FlywayJdbc("READY");
        var inspectionPending = new java.util.concurrent.CountDownLatch(1);
        var retirementStarted = new java.util.concurrent.CountDownLatch(1);
        var rows = mock(ResultSet.class);
        var statement = mock(Statement.class);
        when(statement.executeQuery(anyString())).thenAnswer(ignored -> {
            inspectionPending.countDown();
            assertTrue(retirementStarted.await(5, java.util.concurrent.TimeUnit.SECONDS));
            if (driverFails) throw new SQLException(fixture.diagnostic);
            return rows;
        });
        Driver driver = mock(Driver.class);
        var connections = new AtomicInteger();
        when(driver.connect(eq(Target.TEST.url()), any())).thenAnswer(ignored -> {
            var connection = fixture.open();
            if (connections.incrementAndGet() > 1) {
                when(connection.createStatement()).thenReturn(statement);
            }
            return connection;
        });
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(com.zaxxer.hikari.HikariDataSource.class);
        var previousLevel = logger.getLevel();
        var listener = new ch.qos.logback.core.AppenderBase<ch.qos.logback.classic.spi.ILoggingEvent>() {
            @Override protected void append(ch.qos.logback.classic.spi.ILoggingEvent event) {
                if (event.getFormattedMessage().endsWith(" - Shutdown initiated...")) {
                    retirementStarted.countDown();
                }
            }
        };
        var usedSource = new java.util.concurrent.atomic.AtomicReference<javax.sql.DataSource>();
        var stub = input(driver);
        var testInput = new FoundationMigrationTool.MigrationInput(stub.username(), stub.password(),
                "jobridge_test_migrator@localhost", "10.11.20-MariaDB", stub.dataDirectory(), stub.sqlModes(), driver);
        Runnable run = () -> FoundationMigrationTool.executeVerified("migrate", "test", testInput,
                VerifiedMigrationResourceProvider::fromApplicationArtifact, (mode, target, source, resources) -> {
                    usedSource.set(source);
                    try (Connection loan = source.getConnection()) {
                        assertFalse(loan.isClosed());
                        assertTrue(inspectionPending.await(5, java.util.concurrent.TimeUnit.SECONDS));
                    } catch (SQLException | InterruptedException failure) {
                        throw new AssertionError(failure);
                    }
                });
        listener.start();
        logger.addAppender(listener);
        try {
            logger.setLevel(ch.qos.logback.classic.Level.INFO);
            if (driverFails) {
                assertEquals("MIGRATION_FAILED", assertThrows(IllegalStateException.class, run::run).getMessage());
            } else {
                assertDoesNotThrow(run::run);
            }
        } finally {
            logger.detachAppender(listener);
            listener.stop();
            logger.setLevel(previousLevel);
        }
        assertEquals(0, retirementStarted.getCount());
        assertThrows(SQLException.class, usedSource.get()::getConnection);
        verify(rows, never()).next();
        verify(statement, never()).executeUpdate(anyString());
        assertTrue(fixture.issuedConnections.stream().allMatch(AtomicBoolean::get));
    }

    private static final class FlywayJdbc {
        private static final Pattern BUSINESS_TABLE = Pattern.compile("CREATE TABLE `([a-z0-9_]+)`\\s*\\(",
                Pattern.CASE_INSENSITIVE);
        private static final List<String> HISTORY_COLUMNS = List.of("installed_rank", "version", "description", "type",
                "script", "checksum", "installed_by", "installed_on", "execution_time", "success");
        private final String diagnostic = "c05-test-" + java.util.UUID.randomUUID();
        private final String scenario;
        private final C05MigrationVerification.Snapshot fixtureSnapshot;
        private final AtomicInteger historyCreates = new AtomicInteger();
        private final AtomicInteger historyIndexes = new AtomicInteger();
        private final AtomicInteger businessDdl = new AtomicInteger();
        private final AtomicInteger lockReleases = new AtomicInteger();
        private final AtomicInteger emptyReads = new AtomicInteger();
        private final AtomicInteger snapshotReads = new AtomicInteger();
        private final AtomicInteger explicitValidateReads = new AtomicInteger();
        private final AtomicInteger wsrepDirectReads = new AtomicInteger();
        private final AtomicInteger wsrepLookupReads = new AtomicInteger();
        private final AtomicInteger warningReads = new AtomicInteger();
        private final AtomicInteger moreResultsReads = new AtomicInteger();
        private final List<C05MigrationVerification.History> history = new ArrayList<>();
        private final Set<String> businessTables = new HashSet<>();
        private final List<AtomicBoolean> issuedConnections = new java.util.concurrent.CopyOnWriteArrayList<>();

        FlywayJdbc(String scenario) { this(scenario, null); }

        FlywayJdbc(String scenario, C05MigrationVerification.Snapshot fixtureSnapshot) {
            this.scenario = scenario;
            this.fixtureSnapshot = fixtureSnapshot;
            if (resumedFixture()) {
                history.addAll(fixtureSnapshot.history());
                fixtureSnapshot.rowCounts().keySet().forEach(businessTables::add);
                if ("SCHOOL_RESUME_BAD_HISTORY".equals(scenario)) {
                    var h = history.getFirst();
                    history.set(0, new C05MigrationVerification.History(h.rank(), h.version(), h.description(),
                            h.type(), h.script(), h.checksum() + 1, h.installedBy(), h.installedOn(), h.executionTime(), h.success()));
                }
            }
        }

        private boolean resumedFixture() { return scenario.startsWith("SCHOOL_RESUME_"); }
        private boolean schoolFixture() { return "SCHOOL_T06_T07".equals(scenario) || resumedFixture(); }
        private Target fixtureTarget() { return "CD_IT_T06_T07".equals(scenario) ? Target.CD_IT : Target.TEST; }
        private boolean historyExists() { return resumedFixture() || historyCreates.get() > 0; }

        Connection open() throws SQLException {
            Connection connection = mock(Connection.class);
            var closed = new AtomicBoolean();
            issuedConnections.add(closed);
            var autoCommit = new AtomicBoolean(true);
            when(connection.isClosed()).thenAnswer(ignored -> closed.get());
            when(connection.isValid(1)).thenAnswer(ignored -> !closed.get());
            doAnswer(ignored -> {
                if ("CLOSE".equals(scenario) || "PRECHECK_AND_CLOSE".equals(scenario)) {
                    throw new SQLException(diagnostic);
                }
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
            boolean school = schoolFixture();
            when(metadata.getDatabaseProductVersion()).thenReturn(school ? "10.4.32-MariaDB" : "10.11.20-MariaDB");
            when(metadata.getDatabaseMajorVersion()).thenReturn(10);
            when(metadata.getDatabaseMinorVersion()).thenReturn(school ? 4 : 11);
            when(metadata.getDriverName()).thenReturn("MariaDB Connector/J");
            when(metadata.getDriverVersion()).thenReturn("3.5.11");
            when(metadata.getURL()).thenReturn(school ? jp.jobridge.attendance.config.DatabaseEnvironment.SCHOOL.url("test")
                    : fixtureTarget().url());
            when(metadata.getTables(nullable(String.class), nullable(String.class), anyString(), nullable(String[].class)))
                    .thenAnswer(ignored -> result(historyExists(), historyExists() ? 1 : 0, null));
            when(connection.createStatement()).thenAnswer(ignored -> {
                Statement statement = mock(Statement.class);
                var updateCount = new AtomicInteger(-1);
                var pendingWarning = new AtomicBoolean();
                when(statement.getUpdateCount()).thenAnswer(call -> updateCount.get());
                if ("WARNING_CHAIN".equals(scenario)) {
                    when(statement.getMoreResults()).thenAnswer(call -> {
                        moreResultsReads.incrementAndGet();
                        updateCount.set(-1);
                        return false;
                    });
                    when(statement.getWarnings()).thenAnswer(call -> {
                        if (!pendingWarning.compareAndSet(true, false)) return null;
                        warningReads.incrementAndGet();
                        var warning = new java.sql.SQLWarning(diagnostic, null, 1000, new SQLException(diagnostic));
                        warning.setNextWarning(new java.sql.SQLWarning(diagnostic, null, 1001));
                        return warning;
                    });
                }
                when(statement.executeQuery(anyString())).thenAnswer(call -> {
                    String sql = call.getArgument(0);
                    if (fixtureSnapshot == null || sql.contains("@@global.datadir")) {
                        return inspection(autoCommit.get(), !"INITIALIZE".equals(scenario));
                    }
                    if (fixtureTarget() == Target.CD_IT) {
                        assertFalse(sql.contains("jobridge_attendance_test"));
                        assertTrue(sql.contains("jobridge_attendance_cd_it"));
                    }
                    boolean empty = !historyExists();
                    if (sql.contains("information_schema.TABLES")) {
                        (empty ? emptyReads : snapshotReads).incrementAndGet();
                        if ("PRECHECK".equals(scenario) || "PRECHECK_AND_CLOSE".equals(scenario)) {
                            throw new SQLException(diagnostic);
                        }
                    }
                    var snapshot = new C05MigrationVerification.Snapshot(fixtureSnapshot.tables(),
                            fixtureSnapshot.columns(), fixtureSnapshot.constraints(), fixtureSnapshot.indexes(),
                            fixtureSnapshot.rowCounts(), List.copyOf(history));
                    return C05MigrationVerificationTests.metadataRows(snapshot, empty, sql, (query, rows) -> { });
                });
                doAnswer(call -> {
                    int before = businessDdl.get();
                    boolean result = executeDdl(call.getArgument(0));
                    if ("WARNING_CHAIN".equals(scenario)) {
                        updateCount.set(0);
                        pendingWarning.set(before == 0 && businessDdl.get() == 1);
                    }
                    return result;
                }).when(statement).execute(anyString());
                return statement;
            });
            when(connection.prepareStatement(anyString())).thenAnswer(call -> {
                String sql = call.getArgument(0);
                PreparedStatement statement = mock(PreparedStatement.class);
                var parameters = new HashMap<Integer, Object>();
                if (fixtureSnapshot != null) {
                    doAnswer(value -> recordParameter(parameters, value)).when(statement).setInt(anyInt(), anyInt());
                    doAnswer(value -> recordParameter(parameters, value)).when(statement).setString(anyInt(), anyString());
                    doAnswer(value -> recordParameter(parameters, value)).when(statement).setBoolean(anyInt(), anyBoolean());
                    when(statement.executeUpdate()).thenAnswer(ignored -> insertHistory(sql, parameters));
                }
                when(statement.executeQuery()).thenAnswer(ignored -> query(sql, parameters));
                when(statement.execute()).thenAnswer(ignored -> {
                    if (sql.startsWith("SELECT RELEASE_LOCK(")) {
                        lockReleases.incrementAndGet();
                        if (fixtureSnapshot != null) return true;
                        throw new SQLException(diagnostic, "HY000", 1);
                    }
                    if (sql.startsWith("SET foreign_key_checks=")) return false;
                    if (fixtureSnapshot != null && sql.equals(
                            "SELECT * FROM `" + fixtureTarget().schema + "`.`flyway_schema_history` FOR UPDATE")) {
                        if ("HISTORY_LOCK".equals(scenario)) {
                            throw new SQLException(diagnostic, "INVALID_" + diagnostic, 1142);
                        }
                        return true;
                    }
                    throw new SQLException(diagnostic);
                });
                when(statement.getResultSet()).thenAnswer(ignored -> result(true, 1, "1"));
                return statement;
            });
            return connection;
        }

        private boolean executeDdl(String text) throws SQLException {
            String sql = text.replaceFirst("(?m)\\A(?:\\s*--[^\\r\\n]*\\R)*", "")
                    .stripLeading().toUpperCase(Locale.ROOT);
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
            var table = BUSINESS_TABLE.matcher(sql);
            if (fixtureSnapshot != null && table.lookingAt()
                    && businessTables.add(table.group(1).toLowerCase(Locale.ROOT))) return false;
            throw new SQLException(diagnostic);
        }

        private static Object recordParameter(Map<Integer, Object> parameters,
                org.mockito.invocation.InvocationOnMock call) {
            parameters.put(call.getArgument(0), call.getArgument(1));
            return null;
        }

        private int insertHistory(String sql, Map<Integer, Object> parameters) throws SQLException {
            if (!sql.startsWith("INSERT INTO") || !sql.contains("flyway_schema_history")) {
                throw new SQLException(diagnostic);
            }
            history.add(new C05MigrationVerification.History((Integer) parameters.get(1), (String) parameters.get(2),
                    (String) parameters.get(3), (String) parameters.get(4), (String) parameters.get(5),
                    (Integer) parameters.get(6), (String) parameters.get(7), "2000-01-01 00:00:00",
                    (Integer) parameters.get(8), (Boolean) parameters.get(9)));
            return 1;
        }

        private ResultSet query(String text, Map<Integer, Object> parameters) throws SQLException {
            String sql = text.strip().toUpperCase(Locale.ROOT);
            if (sql.startsWith("SELECT CASE") && sql.contains("FROM INFORMATION_SCHEMA.GLOBAL_VARIABLES")
                    && sql.endsWith("WHERE VARIABLE_NAME = 'WSREP_ON'")) {
                wsrepLookupReads.incrementAndGet();
                assertTrue(sql.contains("WHEN COUNT(*) = 0 THEN 0"));
                assertTrue(sql.contains("WHEN COUNT(*) = 1 AND MIN(CAST(VARIABLE_VALUE AS BINARY)) = 'OFF' THEN 1"));
                assertTrue(sql.contains("WHEN COUNT(*) = 1 AND MIN(CAST(VARIABLE_VALUE AS BINARY)) = 'ON' THEN 2"));
                if ("WSREP_READ_ERROR".equals(scenario)) throw new SQLException(diagnostic, "HY000", 1193);
                int state = switch (scenario) {
                    case "WSREP_ABSENT", "SCHOOL_T06_T07", "SCHOOL_RESUME_OK", "SCHOOL_RESUME_NO_T07", "SCHOOL_RESUME_BAD_HISTORY" -> 0;
                    case "WSREP_ON" -> 2;
                    case "WSREP_INVALID" -> 3;
                    default -> 1;
                };
                ResultSet row = result(!"WSREP_NO_RESULT_ROW".equals(scenario), state, null);
                if ("WSREP_DUPLICATE_ROWS".equals(scenario)) when(row.next()).thenReturn(true, true, false);
                if ("WSREP_NULL".equals(scenario)) when(row.wasNull()).thenReturn(true);
                return row;
            }
            if (sql.equals("SELECT DATABASE()")) return result(true, 0, fixtureTarget().schema);
            if (sql.equals("SELECT VERSION()")) return result(true, 0,
                    schoolFixture() ? "10.4.32-MariaDB" : "10.11.20-MariaDB");
            if (sql.equals("SELECT SUBSTRING_INDEX(USER(),'@',1)")) return result(true, 0, fixtureTarget().user);
            if (sql.equals("SELECT @@FOREIGN_KEY_CHECKS")) return result(true, 1, "1");
            if (sql.equals("SELECT @@GLOBAL.WSREP_ON")) {
                wsrepDirectReads.incrementAndGet();
                if ("WSREP_ABSENT".equals(scenario)) throw new SQLException(diagnostic, "HY000", 1193);
                return result(true, 0, "0");
            }
            if (sql.equals("SELECT @@SQL_SAFE_UPDATES") && "OTHER_UNKNOWN_VARIABLE".equals(scenario)) {
                throw new SQLException(diagnostic, "HY000", 1193);
            }
            if (sql.equals("SELECT @@SQL_SAFE_UPDATES")
                    || sql.startsWith("SELECT SUM(FOUND)")) return result(true, 0, "0");
            if (sql.equals("SELECT GET_LOCK(?,10)")) {
                return result(true, "LOCK_REJECT".equals(scenario) ? 0 : 1, "1");
            }
            if (sql.startsWith("SELECT COUNT(1) FROM INFORMATION_SCHEMA.SCHEMATA")) return result(true, 1, "1");
            if (sql.startsWith("SELECT EVENT_NAME FROM INFORMATION_SCHEMA.EVENTS")
                    || sql.startsWith("SELECT VARIABLE_NAME FROM INFORMATION_SCHEMA.USER_VARIABLES")
                    || sql.startsWith("SHOW DATABASES LIKE")) return result(false, 0, null);
            if (fixtureSnapshot != null && sql.startsWith("SELECT") && sql.contains("FLYWAY_SCHEMA_HISTORY")) {
                if (snapshotReads.get() == 3) {
                    explicitValidateReads.incrementAndGet();
                    if ("VALIDATE".equals(scenario)) throw new SQLException(diagnostic);
                }
                return historyRows((Integer) parameters.getOrDefault(1, -1));
            }
            throw new SQLException(diagnostic);
        }

        private ResultSet historyRows(int afterRank) throws SQLException {
            var matching = history.stream().filter(h -> h.rank() > afterRank).toList();
            var cursor = new AtomicInteger(-1);
            var rows = mock(ResultSet.class);
            var metadata = mock(java.sql.ResultSetMetaData.class);
            when(metadata.getColumnCount()).thenReturn(HISTORY_COLUMNS.size());
            when(metadata.getColumnName(anyInt())).thenAnswer(call -> HISTORY_COLUMNS.get(call.<Integer>getArgument(0) - 1));
            when(rows.getMetaData()).thenReturn(metadata);
            when(rows.next()).thenAnswer(ignored -> cursor.incrementAndGet() < matching.size());
            when(rows.getInt(anyInt())).thenAnswer(call -> {
                var row = matching.get(cursor.get());
                return switch (HISTORY_COLUMNS.get(call.<Integer>getArgument(0) - 1)) {
                    case "installed_rank" -> row.rank();
                    case "checksum" -> row.checksum()
                            + ("LIBRARY_VALIDATE".equals(scenario) && snapshotReads.get() == 3 ? 1 : 0);
                    case "execution_time" -> row.executionTime();
                    default -> throw new SQLException(diagnostic);
                };
            });
            when(rows.getString(anyInt())).thenAnswer(call -> {
                var row = matching.get(cursor.get());
                return switch (HISTORY_COLUMNS.get(call.<Integer>getArgument(0) - 1)) {
                    case "version" -> row.version();
                    case "description" -> row.description();
                    case "type" -> row.type();
                    case "script" -> row.script();
                    case "installed_by" -> row.installedBy();
                    case "installed_on" -> row.installedOn();
                    default -> throw new SQLException(diagnostic);
                };
            });
            when(rows.getBoolean(10)).thenAnswer(ignored -> matching.get(cursor.get()).success());
            when(rows.getTimestamp(8)).thenAnswer(ignored ->
                    java.sql.Timestamp.valueOf(matching.get(cursor.get()).installedOn()));
            return rows;
        }

        private ResultSet inspection(boolean autoCommit, boolean foreignKeys) throws SQLException {
            ResultSet rows = mock(ResultSet.class);
            when(rows.next()).thenReturn(true, false);
            boolean school = schoolFixture();
            String[] fields = {school ? "10.4.32-MariaDB" : "10.11.20-MariaDB", school ? "3306" : "3307", fixtureTarget().schema,
                    fixtureTarget().user + "@localhost", school ? "C:/xampp/mysql/data/" : fixtureTarget() == Target.CD_IT ? "C:\\dev\\codex\\mariadb-isolated\\data\\" : "C:/fixture/", "InnoDB", foreignKeys ? "1" : "0", "1",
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
                    assertEquals(6, resources.getResources("V", new String[]{".sql"}).size());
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
