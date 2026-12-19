package jp.jobridge.attendance.config;

import java.io.Console;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;
import jp.jobridge.attendance.config.DatabaseConnectionFactory.Imp02CdBootstrapResult;
import jp.jobridge.attendance.config.DatabaseConnectionFactory.Imp02CdCleanupFailure;

/** Manual test-classpath entry for the fixed HOME C/D test schema. */
public final class Imp02CdDatabaseEntry {
    private static final String[] ARGUMENTS = {"--imp02cd-connection-check", "--environment=home", "--target=cd_it"};
    private static final String[] BUSINESS = {"--imp02cd-business", "--environment=home", "--target=cd_it"};
    static final String APPROVAL = "APPROVE IMP02CD HOME CD_IT CONNECTION CHECK NONADMIN";
    private static final String BUSINESS_APPROVAL = "APPROVE IMP02CD HOME CD_IT EMPTY EXCLUSIVE NONADMIN";
    private static final String HOST_PROOF = "VERIFIED ALL 14 TABLES EMPTY AND NO OTHER WRITER";

    private Imp02CdDatabaseEntry() { }

    public static void main(String[] args) {
        Result result = run(args, terminal(), Imp02CdDatabaseEntry::quietDriver, System.out::println);
        System.out.println("IMP02CD_RESULT=" + result);
        if (result != Result.PASS) System.exit(1);
    }

    enum Result { PASS, ARGUMENTS, CONSOLE_REQUIRED, TARGET, APPROVAL_REQUIRED, PASSWORD_REQUIRED, STOPPED, CLEANUP_FAILED,
        GATE_CLOSED, RUN_ID }

    interface HostTerminal extends C06DatabaseEntry.Terminal { char[] verifyPassword(); }

    @FunctionalInterface
    interface BusinessCases {
        void execute(Driver driver, String password, Imp02CdDatabaseVerification verifier, String runId,
                Consumer<String> evidence) throws Exception;
    }

    // This source-level gate has no command-line, property, environment, or approval-phrase override.
    private static boolean hostExecutionApproved() { return false; }

    static Result run(String[] args, HostTerminal terminal, Supplier<Driver> driver,
            Consumer<String> evidence) {
        boolean business = Arrays.equals(BUSINESS, args);
        if (!business && !Arrays.equals(ARGUMENTS, args)) return Result.ARGUMENTS;
        if (!hostExecutionApproved()) return Result.GATE_CLOSED;
        return business ? runBusiness(args, terminal, driver, evidence, Imp02CdDatabaseCases::execute)
                : runHost(terminal, driver, evidence, null);
    }

    // DB-independent tests supply a fake JDBC driver and the business case boundary.
    static Result runBusiness(String[] args, HostTerminal terminal, Supplier<Driver> driver,
            Consumer<String> evidence, BusinessCases cases) {
        if (!Arrays.equals(BUSINESS, args)) return Result.ARGUMENTS;
        return runHost(terminal, driver, evidence, java.util.Objects.requireNonNull(cases));
    }

    private static Result runHost(HostTerminal terminal, Supplier<Driver> driver, Consumer<String> evidence,
            BusinessCases cases) {
        if (terminal == null) return Result.CONSOLE_REQUIRED;
        char[] writer = null;
        char[] reader = null;
        try {
            var expected = DatabaseConnectionFactory.IMP02_CD_EXPECTED;
            String runId = terminal.line("RUN_ID: ");
            if (runId == null || !runId.matches("[a-z0-9]{1,24}")) return Result.RUN_ID;
            if (!DatabaseConnectionValidator.CD_URL.equals(terminal.line("Verified JDBC target: "))
                    || !expected.version().equals(terminal.line("Verified MariaDB version: "))
                    || !expected.dataDirectory().equals(terminal.line("Verified datadir: "))
                    || !expected.account().equals(terminal.line("Verified app principal: "))
                    || !DatabaseSessionValidator.cdExpected(true).account().equals(terminal.line("Verified verify principal: ")))
                return Result.TARGET;
            String approval = cases == null ? APPROVAL : BUSINESS_APPROVAL;
            if (cases != null && !HOST_PROOF.equals(terminal.line("Host preflight: " + HOST_PROOF + ": ")))
                return Result.APPROVAL_REQUIRED;
            if (!approval.equals(terminal.line("Enter " + approval + ": "))) return Result.APPROVAL_REQUIRED;
            writer = terminal.password();
            reader = terminal.verifyPassword();
            if (writer == null || writer.length == 0 || reader == null || reader.length == 0 || Arrays.equals(writer, reader))
                return Result.PASSWORD_REQUIRED;
            Driver connector = driver.get();
            evidence.accept("RUN_ID=" + runId + " PHASE=CONNECTION START");
            try (var verifier = new Imp02CdDatabaseVerification(new String(reader), connector)) {
                verifier.checkConnection();
                try (var app = DatabaseConnectionFactory.prepareImp02CdBusiness(new String(writer), connector, Clock.systemUTC())) {
                    app.checkConnection();
                }
                evidence.accept("RUN_ID=" + runId + " PHASE=CONNECTION PASS");
                if (cases != null) cases.execute(connector, new String(writer), verifier, runId, evidence);
            }
            evidence.accept("RUN_ID=" + runId + " PHASE=RELEASE PASS");
            return Result.PASS;
        } catch (Imp02CdCleanupFailure failure) {
            return Result.CLEANUP_FAILED;
        } catch (Exception | AssertionError | LinkageError failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            for (var suppressed : failure.getSuppressed()) {
                if (suppressed instanceof Imp02CdCleanupFailure) return Result.CLEANUP_FAILED;
            }
            return Result.STOPPED;
        } finally {
            if (writer != null) Arrays.fill(writer, '\0');
            if (reader != null) Arrays.fill(reader, '\0');
        }
    }

    static Result checkConnection(String[] args, C06DatabaseEntry.Terminal terminal, Supplier<Driver> driver) {
        if (!Arrays.equals(ARGUMENTS, args)) return Result.ARGUMENTS;
        if (terminal == null) return Result.CONSOLE_REQUIRED;
        char[] password = null;
        try {
            var expected = DatabaseConnectionFactory.IMP02_CD_EXPECTED;
            if (!DatabaseConnectionValidator.CD_URL.equals(terminal.line("Verified JDBC target: "))
                    || !expected.version().equals(terminal.line("Verified MariaDB version: "))
                    || !expected.dataDirectory().equals(terminal.line("Verified datadir: "))
                    || !expected.account().equals(terminal.line("Verified DB principal: "))) return Result.TARGET;
            if (!APPROVAL.equals(terminal.line("Enter " + APPROVAL + ": "))) return Result.APPROVAL_REQUIRED;
            password = terminal.password();
            if (password == null || password.length == 0) return Result.PASSWORD_REQUIRED;
            try (var business = DatabaseConnectionFactory.prepareImp02CdBusiness(new String(password), driver.get(),
                    Clock.systemUTC())) {
                try {
                    business.checkConnection();
                    return Result.PASS;
                } catch (SQLException | RuntimeException failure) {
                    return Result.STOPPED;
                }
            }
        } catch (Imp02CdCleanupFailure failure) {
            return Result.CLEANUP_FAILED;
        } catch (RuntimeException | LinkageError failure) {
            return Result.STOPPED;
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    // The independently approved fixture and write scenario belong to the next gate.
    // This path is exercised with fake JDBC and is not selected by the manual connection check.
    static Imp02CdBootstrapResult initializeTestAdministrator(Driver driver, String password, String login, String name, String hash,
            Clock clock) {
        return DatabaseConnectionFactory.initializeImp02CdAdministrator(password, driver, login, name, hash, clock);
    }

    private static HostTerminal terminal() {
        Console console = System.console();
        if (console == null || !console.isTerminal()) return null;
        return new HostTerminal() {
            @Override public String line(String prompt) { return console.readLine("%s", prompt); }
            @Override public char[] password() { return console.readPassword("C/D app password: "); }
            @Override public char[] verifyPassword() { return console.readPassword("C/D verify password: "); }
        };
    }

    private static Driver quietDriver() {
        C06DatabaseEntry.requireQuietDriver(System::getProperty);
        return new org.mariadb.jdbc.Driver();
    }
}
