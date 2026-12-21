package jp.jobridge.attendance.config;

import java.io.Console;
import java.sql.Driver;
import java.time.Clock;
import java.util.Arrays;
import java.util.function.Consumer;
import java.util.function.Supplier;
import jp.jobridge.attendance.JobridgeAttendanceApplication;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.State;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** QR-IMPL22: manual test-classpath entry that starts the application on 127.0.0.1:8080 against the fixed local-integration schema (QR-IMPL21 target).
 * The normal application never reaches it. The source-level gate below has no command-line, property, environment or phrase override and is CLOSED in the repository.
 * There is no profile and no datasource property, so DatabaseConfig and its refusals stay untouched; the pool and the facts are handed to the context in code.
 * The only secret is the application account's password, typed hidden. The process ends only through the typed STOP command (never Ctrl+C). */
public final class LocalIntegrationEntry {
    private static final String[] ARGUMENTS = {"--local-integration", "--environment=home", "--target=local_it"};
    private static final String[] SCHOOL_ARGUMENTS = {"--local-integration", "--environment=school", "--target=local_it"};
    private static final String[] SCHOOL_ISOLATED_ARGUMENTS = {"--local-integration", "--environment=school-isolated", "--target=local_it"};
    static final String APPROVAL = LocalIntegrationTarget.HOME_PROFILE.approval();
    static final String HOST_PROOF = "VERIFIED RECOVERY STATE NORMAL AND NO OTHER WRITER";
    static final String WORKER_PROOF = "NO OTHER WORKER HANDLES THIS TERMINAL";

    private LocalIntegrationEntry() { }

    // This source-level gate has no command-line, property, environment, or approval-phrase override.
    private static boolean executionApproved() { return false; }

    public static void main(String[] args) {
        Result result = run(args, terminal(), LocalIntegrationEntry::quietDriver, System.out::println, LocalIntegrationEntry::spring);
        System.out.println("LOCALIT_RESULT=" + result);
        if (result != Result.PASS) System.exit(1);
    }

    enum Result { PASS, ARGUMENTS, GATE_CLOSED, CONSOLE_REQUIRED, TARGET, APPROVAL_REQUIRED, PASSWORD_REQUIRED, CHECKS_FAILED, STOPPED }

    interface Host {
        String line(String prompt);
        char[] secret(String prompt);
        void secretOut(String text);
        /** Shows the new QR token as an image in a window (memory only, nothing saved). Default: no image. */
        default void qrImage(String token) { }
    }
    /** Starts the web application over the given pool and facts; closing it stops the web server. */
    @FunctionalInterface interface Launcher { AutoCloseable launch(ValidatingDataSource source, LocalIntegrationFacts facts) throws Exception; }

    static Result run(String[] args, Host host, Supplier<Driver> driver, Consumer<String> evidence, Launcher launcher) {
        LocalIntegrationTarget.Profile profile = Arrays.equals(ARGUMENTS, args) ? LocalIntegrationTarget.HOME_PROFILE
                : Arrays.equals(SCHOOL_ARGUMENTS, args) ? LocalIntegrationTarget.SCHOOL_PROFILE
                : Arrays.equals(SCHOOL_ISOLATED_ARGUMENTS, args) ? LocalIntegrationTarget.SCHOOL_ISOLATED_PROFILE : null;
        if (profile == null) return Result.ARGUMENTS;
        if (!executionApproved()) return Result.GATE_CLOSED;
        return runApproved(host, () -> DatabaseConnectionFactory.prepareLocalIntegrationPool(passwordHolder(host), driver.get(), profile), evidence, launcher, Clock.systemUTC(), profile);
    }
    private static String passwordHolder(Host host) { return PASSWORD.get(); }
    private static final ThreadLocal<String> PASSWORD = new ThreadLocal<>();

    /** Everything after the gate. Tests supply the pool factory (the real pool needs the real server) and the launcher. */
    static Result runApproved(Host host, Supplier<ValidatingDataSource> pool, Consumer<String> evidence, Launcher launcher, Clock clock) {
        return runApproved(host, pool, evidence, launcher, clock, LocalIntegrationTarget.HOME_PROFILE);
    }

    static Result runApproved(Host host, Supplier<ValidatingDataSource> pool, Consumer<String> evidence, Launcher launcher, Clock clock, LocalIntegrationTarget.Profile profile) {
        if (host == null) return Result.CONSOLE_REQUIRED;
        char[] password = null;
        ValidatingDataSource source = null;
        AutoCloseable app = null;
        try {
            if (!profile.url().equals(host.line("Verified JDBC target: "))
                    || !profile.version().equals(host.line("Verified MariaDB version: "))
                    || !profile.dataDirectory().equals(host.line("Verified datadir: "))
                    || !(LocalIntegrationTarget.APP).equals(host.line("Verified app principal: "))) return Result.TARGET;
            boolean stateOk = HOST_PROOF.equals(host.line("Host preflight: " + HOST_PROOF + ": "));
            if (!profile.approval().equals(host.line("Enter " + profile.approval() + ": "))) return Result.APPROVAL_REQUIRED;
            password = host.secret("Local integration app password: ");
            if (password == null || password.length == 0) return Result.PASSWORD_REQUIRED;
            PASSWORD.set(new String(password));
            source = pool.get();
            PASSWORD.remove();
            var key = LocalIntegrationFactSources.generatedKey();
            var proof = new LocalIntegrationStartupChecks.OperatorProof(stateOk, stateOk);
            var trustedTime = LocalIntegrationFactSources.monotonicTime(clock);
            var safety = LocalIntegrationFactSources.startupEvidence(State.NORMAL, LocalIntegrationStartupChecks.established(source, clock, proof, key, trustedTime));
            LocalIntegrationOperator.describe(safety.get()).forEach(l -> evidence.accept("STARTUP " + l));
            if (!RecoverySafetyPolicy.normalOperationCandidate(safety.get())) return Result.CHECKS_FAILED;
            var facts = new LocalIntegrationFacts(key, safety, LocalIntegrationFactSources.noReconcileAdmin(), trustedTime);
            app = launcher.launch(source, facts);
            evidence.accept("APPLICATION started on 127.0.0.1:8080; commands: STATUS | BOOTSTRAP | TERMINAL | QR | ACTIVATE | STOP");
            var operator = new LocalIntegrationOperator(source, clock, evidence, host::secretOut, host::qrImage);
            while (true) {
                String command = host.line("COMMAND> ");
                if (command == null) return Result.STOPPED;
                switch (command.strip()) {
                    case "STOP" -> { return Result.PASS; }
                    case "STATUS" -> LocalIntegrationOperator.describe(safety.get()).forEach(l -> evidence.accept("STATUS " + l));
                    case "BOOTSTRAP" -> {
                        char[] initial = host.secret("Initial administrator password (changed at first login): ");
                        char[] again = host.secret("Repeat the password: ");
                        try {
                            if (initial == null || again == null || !Arrays.equals(initial, again)) evidence.accept("BOOTSTRAP REFUSED passwords differ");
                            else evidence.accept("BOOTSTRAP status=" + operator.bootstrap(host.line("Login id: "), host.line("Display name: "), initial));
                        } finally { if (initial != null) Arrays.fill(initial, '\0'); if (again != null) Arrays.fill(again, '\0'); }
                    }
                    case "TERMINAL" -> operator.registerTerminal(number(host.line("Administrator staff id: ")), host.line("Terminal name: "));
                    case "QR" -> operator.issueQr(number(host.line("Staff id: ")), number(host.line("User id: ")));
                    case "ACTIVATE" -> {
                        long staff = number(host.line("Administrator staff id: ")), terminal = number(host.line("Terminal id: "));
                        if (WORKER_PROOF.equals(host.line("Type " + WORKER_PROOF + ": "))) operator.activateTerminal(staff, terminal, key, safety);
                        else evidence.accept("ACTIVATE REFUSED attestation missing");
                    }
                    default -> evidence.accept("UNKNOWN COMMAND");
                }
            }
        } catch (Exception | LinkageError failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            // Class name and, for the project's own rejection types, the reason name only: never a driver message, SQL or parameter.
            evidence.accept("STOP " + failure.getClass().getName() + (failure instanceof IllegalStateException && failure.getClass().getName().startsWith("jp.jobridge.") ? " " + failure.getMessage() : ""));
            return Result.STOPPED;
        } finally {
            PASSWORD.remove();
            if (password != null) Arrays.fill(password, '\0');
            try { if (app != null) app.close(); } catch (Exception ignored) { }
            if (source != null) { try { source.close(); } catch (RuntimeException ignored) { } }
        }
    }
    private static long number(String text) {
        try { return text == null ? 0 : Long.parseLong(text.strip()); } catch (NumberFormatException invalid) { return 0; }
    }

    private static AutoCloseable spring(ValidatingDataSource source, LocalIntegrationFacts facts) {
        ConfigurableApplicationContext context = new SpringApplicationBuilder(JobridgeAttendanceApplication.class,
                LocalIntegrationConfiguration.class, QrTerminalWebConfiguration.class)
                .initializers((ApplicationContextInitializer<ConfigurableApplicationContext>) c -> {
                    c.getBeanFactory().registerSingleton("localIntegrationSource", source);
                    c.getBeanFactory().registerSingleton("localIntegrationFacts", facts);
                }).run(new String[0]);
        return context;
    }

    private static Host terminal() {
        Console console = System.console();
        if (console == null) return null;
        try { if (!Boolean.TRUE.equals(Console.class.getMethod("isTerminal").invoke(console))) return null; }
        catch (NoSuchMethodException older) { /* a JDK without the method: System.console() is already interactive-only */ }
        catch (ReflectiveOperationException failure) { return null; }
        return new Host() {
            @Override public String line(String prompt) { return console.readLine("%s", prompt); }
            @Override public char[] secret(String prompt) { return console.readPassword("%s", prompt); }
            @Override public void secretOut(String text) { console.printf("%s%n", text); }
            @Override public void qrImage(String token) { QrImageWindow.show(token); }
        };
    }

    private static Driver quietDriver() {
        C06DatabaseEntry.requireQuietDriver(System::getProperty);
        return new org.mariadb.jdbc.Driver();
    }
}
