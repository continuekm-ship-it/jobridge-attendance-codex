package jp.jobridge.attendance.config.migration;

import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.logging.Log;
import org.flywaydb.core.api.logging.LogCreator;
import org.flywaydb.core.internal.logging.multi.MultiLogCreator;
import org.slf4j.ILoggerFactory;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.LoggerContext;
import jp.jobridge.attendance.config.DatabaseConnectionFactory;
import jp.jobridge.attendance.config.DatabaseEnvironment;
import jp.jobridge.attendance.config.migration.MigrationSafetyValidator.Target;

/** Explicit test-only migration entry point. */
public final class FoundationMigrationTool {
    private FoundationMigrationTool() { }

    // This switch gates the fixed test entry. Operator approval is still required at runtime.
    private static final boolean C05_ENTRY_VERIFIED = true;
    // Fixed refusal. A separately approved operator artifact may change this source only after GATE-03.
    private static final boolean CD_IT_ENTRY_VERIFIED = false;
    private static final String[] CD_IT_ARGS = {"--c05-cd-it", "--target=cd_it", "--environment=home"};
    private static final String CD_IT_T06 = "APPROVE HOME CD_IT T06 EMPTY EXCLUSIVE PRESERVED";
    private static final String CD_IT_T07 = "APPROVE HOME CD_IT T07";
    private static final String CD_IT_VERSION = "10.11.20-MariaDB";
    private static final String CD_IT_DATADIR = "C:\\dev\\codex\\mariadb-isolated\\data\\";
    private static final class EntryRejected extends IllegalStateException {
        private EntryRejected(String code) {
            super(code, null);
        }
    }

    private enum Stage {
        C05_FLYWAY_SETUP, C05_T06_PRECHECK, C05_T06_MIGRATE, C05_T06_SNAPSHOT, C05_T07_APPROVAL,
        C05_T07_SNAPSHOT, C05_T07_MIGRATE, C05_T07_VALIDATE, C05_RESUME_PENDING_CHECK
    }

    private static <T> T atStage(Stage stage, DataSource source, Supplier<T> operation) {
        try {
            return operation.get();
        } catch (EntryRejected | C05MigrationVerification.Rejected failure) {
            throw failure;
        } catch (RuntimeException failure) {
            switch (stage) {
                case C05_FLYWAY_SETUP, C05_T06_MIGRATE, C05_T07_MIGRATE, C05_T07_VALIDATE, C05_RESUME_PENDING_CHECK ->
                    DatabaseConnectionFactory.stopC05AfterLibraryFailure(source);
                default -> { }
            }
            throw new EntryRejected(stage.name());
        }
    }

    private static final String[] C05_ARGS = {"--c05-t06", "--target=test"};
    private static final String[] SCHOOL_ARGS = {"--c05-t06", "--target=test", "--environment=school"};
    private static final String[] SCHOOL_RESUME_ARGS = {"--c05-resume", "--target=test", "--environment=school"};
    private static final String SCHOOL_RESUME = "APPROVE SCHOOL C05 RESUME EXISTING FIVE PRESERVED";
    private static final String C05_ACCOUNT = "jobridge_test_migrator@localhost";
    private static final String T06_CONFIRMATION = "APPROVE C05 T06 BKP-C05-PRE";
    private static final String T07_CONFIRMATION = "APPROVE C05 T07";
    private static final String SCHOOL_T06 = "APPROVE SCHOOL C05 T06 EMPTY TEST PRESERVED";
    private static final String SCHOOL_T07 = "APPROVE SCHOOL C05 T07";

    private static DatabaseEnvironment entryEnvironment(String[] args) {
        if (Arrays.equals(args, C05_ARGS)) return DatabaseEnvironment.HOME;
        if (Arrays.equals(args, SCHOOL_ARGS) || Arrays.equals(args, SCHOOL_RESUME_ARGS)) return DatabaseEnvironment.SCHOOL;
        throw MigrationSafetyValidator.rejected("MIGRATION_NOT_APPROVED");
    }
    private static final Pattern C05_VERSION = Pattern.compile("10\\.11\\.20-MariaDB(?:[-+][a-zA-Z0-9._+-]+)?");
    private static final Pattern C05_DATADIR = Pattern.compile("[a-zA-Z]:[\\\\/][^\\p{Cntrl}]+[\\\\/]");
    private static final Set<String> C05_SQL_MODES = Set.of("STRICT_TRANS_TABLES", "ERROR_FOR_DIVISION_BY_ZERO",
            "NO_AUTO_CREATE_USER", "NO_ENGINE_SUBSTITUTION", "NO_ZERO_DATE", "NO_ZERO_IN_DATE");

    public static void main(String[] args) {
        boolean cdIt = Arrays.equals(args, CD_IT_ARGS);
        if (cdIt) {
            if (!CD_IT_ENTRY_VERIFIED) throw MigrationSafetyValidator.rejected("CD_IT_ENTRY_VERIFICATION_PENDING");
        } else entryEnvironment(args);
        if (!C05_ENTRY_VERIFIED) throw MigrationSafetyValidator.rejected("C05_ENTRY_VERIFICATION_PENDING");
        Console console = System.console();
        Terminal terminal = console == null ? null : new Terminal() {
            @Override public boolean isTerminal() { return console.isTerminal(); }
            @Override public String line(String prompt) { return console.readLine("%s", prompt); }
            @Override public char[] password() { return console.readPassword("%s", cdIt ? "CD_IT migrator password: " : "Test migrator password: "); }
        };
        EntryResult result = cdIt
                ? runCdItEntry(args, terminal, () -> prepareEntry(Target.CD_IT),
                        (expectation, password, preparation, io) -> runC05(expectation, password, preparation, io, Target.CD_IT))
                : runEntry(args, terminal, FoundationMigrationTool::prepareEntry);
        if (Arrays.equals(args, SCHOOL_RESUME_ARGS)) {
            console.printf("C05 EXISTING T06 VERIFIED, existingApplied=5, migrationsExecuted=%d%n", result.firstApplied);
        } else {
            console.printf("C05 T06 PASS, migrationsExecuted=%d%n", result.firstApplied);
        }
        if (result.secondApplied != null) {
            console.printf("C05 T07 PASS, migrationsExecuted=%d, validate=PASS%n", result.secondApplied);
        } else {
            console.printf("C05 T07 NOT_RUN%n");
        }
    }

    interface Terminal {
        boolean isTerminal();
        String line(String prompt);
        char[] password();
    }

    record EntryPreparation(VerifiedMigrationResourceProvider resources, C05MigrationVerification verification,
            Driver driver) { }
    record ServerExpectation(String version, String dataDirectory, DatabaseEnvironment environment, boolean resume) {
        ServerExpectation(String version, String dataDirectory) {
            this(version, dataDirectory, DatabaseEnvironment.HOME, false);
        }
        ServerExpectation(String version, String dataDirectory, DatabaseEnvironment environment) {
            this(version, dataDirectory, environment, false);
        }
    }
    record EntryResult(int firstApplied, Integer secondApplied) { }

    @FunctionalInterface
    interface EntryOperation {
        EntryResult run(ServerExpectation expectation, char[] password, EntryPreparation preparation, Terminal terminal);
    }

    static EntryResult runEntry(String[] args, Terminal terminal, Supplier<EntryPreparation> prepare) {
        return runEntry(args, terminal, prepare, FoundationMigrationTool::runC05);
    }

    static EntryResult runEntry(String[] args, Terminal terminal, Supplier<EntryPreparation> prepare,
            EntryOperation operation) {
        var environment = entryEnvironment(args);
        boolean school = environment == DatabaseEnvironment.SCHOOL;
        boolean resume = Arrays.equals(args, SCHOOL_RESUME_ARGS);
        if (!C05_ENTRY_VERIFIED) throw MigrationSafetyValidator.rejected("C05_ENTRY_VERIFICATION_PENDING");
        try {
            if (terminal == null || !terminal.isTerminal()) {
                throw new EntryRejected("C05_CONSOLE_REQUIRED");
            }
            String version = terminal.line("Administrator-verified full MariaDB version: ");
            String dataDirectory = terminal.line("Administrator-verified test datadir: ");
            if (school ? !environment.matchesSchoolServer(version, dataDirectory)
                    : (version == null || !C05_VERSION.matcher(version).matches()
                    || dataDirectory == null || !C05_DATADIR.matcher(dataDirectory).matches()
                    || Arrays.asList(dataDirectory.split("[\\\\/]")).contains("..")
                    || Arrays.asList(dataDirectory.split("[\\\\/]")).contains("."))) {
                throw new EntryRejected("C05_SERVER_EXPECTATION");
            }
            String confirmation = resume ? SCHOOL_RESUME : school ? SCHOOL_T06 : T06_CONFIRMATION;
            String prompt = resume ? "Confirm school permission, exclusive existing five migrations and preservation. Enter "
                    + SCHOOL_RESUME + ": " : school ? "Confirm school permission, empty dedicated test and authorized preservation. Enter "
                    + SCHOOL_T06 + ": " : "Confirm authorized T06, administrator checks, empty test schema and BKP-C05-PRE. "
                    + "Enter APPROVE C05 T06 BKP-C05-PRE: ";
            if (!confirmation.equals(terminal.line(prompt))) {
                throw new EntryRejected(resume ? "C05_RESUME_NOT_APPROVED" : "C05_T06_NOT_APPROVED");
            }
            EntryPreparation prepared;
            try {
                prepared = prepare.get();
            } catch (EntryRejected | C05MigrationVerification.Rejected failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new EntryRejected("C05_ENTRY_PREPARATION");
            }
            if (prepared == null) throw new EntryRejected("C05_ENTRY_PREPARATION");
            char[] password = terminal.password();
            if (password == null) throw new EntryRejected("C05_CREDENTIAL_REQUIRED");
            try {
                if (password.length == 0) {
                    throw new EntryRejected("C05_CREDENTIAL_REQUIRED");
                }
                return operation.run(new ServerExpectation(version, dataDirectory, environment, resume), password, prepared, terminal);
            } finally {
                Arrays.fill(password, '\0');
            }
        } catch (EntryRejected | C05MigrationVerification.Rejected | DatabaseConnectionFactory.C05SourceFailure failure) {
            // Copy only trusted codes. Resource cleanup may have added an independent failure.
            boolean shutdownFailed = Arrays.stream(failure.getSuppressed())
                    .anyMatch(item -> item instanceof DatabaseConnectionFactory.C05SourceFailure sourceFailure
                            && sourceFailure.shutdownFailed());
            String code = failure.getMessage() + (shutdownFailed ? " C05_SOURCE_SHUTDOWN" : "");
            throw new IllegalStateException(code, null);
        } catch (RuntimeException failure) {
            // Messages from console implementations, drivers, Flyway and callbacks are not trusted.
            throw MigrationSafetyValidator.rejected("C05_ENTRY_STOPPED");
        }
    }

    // An injected operation is for DB-independent tests; the actual operation is private and main remains closed.
    static EntryResult runCdItEntry(String[] args, Terminal terminal, Supplier<EntryPreparation> prepare,
            EntryOperation operation) {
        if (!Arrays.equals(args, CD_IT_ARGS)) throw MigrationSafetyValidator.rejected("MIGRATION_NOT_APPROVED");
        try {
            if (terminal == null || !terminal.isTerminal()) throw new EntryRejected("C05_CONSOLE_REQUIRED");
            String version = terminal.line("Administrator-verified HOME CD_IT full MariaDB version: ");
            String directory = terminal.line("Administrator-verified HOME CD_IT datadir: ");
            if (!CD_IT_VERSION.equals(version) || !CD_IT_DATADIR.equals(directory)) {
                throw new EntryRejected("CD_IT_SERVER_EXPECTATION");
            }
            if (!CD_IT_T06.equals(terminal.line("Confirm approved HOME/CD_IT, dedicated migrator, empty exclusive schema and preservation. Enter " + CD_IT_T06 + ": "))) {
                throw new EntryRejected("C05_T06_NOT_APPROVED");
            }
            EntryPreparation prepared = prepare.get();
            if (prepared == null) throw new EntryRejected("C05_ENTRY_PREPARATION");
            char[] password = terminal.password();
            if (password == null) throw new EntryRejected("C05_CREDENTIAL_REQUIRED");
            try {
                if (password.length == 0 || java.nio.CharBuffer.wrap(password).chars().allMatch(Character::isWhitespace)) {
                    throw new EntryRejected("C05_CREDENTIAL_REQUIRED");
                }
                return operation.run(new ServerExpectation(version, directory), password, prepared, terminal);
            } finally { Arrays.fill(password, '\0'); }
        } catch (EntryRejected | C05MigrationVerification.Rejected | DatabaseConnectionFactory.C05SourceFailure failure) {
            boolean shutdownFailed = Arrays.stream(failure.getSuppressed()).anyMatch(item ->
                    item instanceof DatabaseConnectionFactory.C05SourceFailure sourceFailure && sourceFailure.shutdownFailed());
            throw new IllegalStateException(failure.getMessage() + (shutdownFailed ? " C05_SOURCE_SHUTDOWN" : ""), null);
        } catch (RuntimeException failure) {
            throw MigrationSafetyValidator.rejected("C05_ENTRY_STOPPED");
        }
    }

    private static EntryPreparation prepareEntry() { return prepareEntry(Target.TEST); }

    private static EntryPreparation prepareEntry(Target target) {
        if (System.getProperty("hikaricp.configurationFile") != null) {
            throw new EntryRejected("C05_FORBIDDEN_SETTING");
        }
        requireSafeDriverLogging(System::getProperty, LoggerFactory::getILoggerFactory);
        var resources = VerifiedMigrationResourceProvider.fromApplicationArtifact();
        var verification = C05MigrationVerification.load(resources, target);
        try {
            Driver driver = DriverManager.getDriver(target.url());
            if (!"org.mariadb.jdbc.Driver".equals(driver.getClass().getName())) {
                throw new EntryRejected("C05_DRIVER");
            }
            return new EntryPreparation(resources, verification, driver);
        } catch (SQLException failure) {
            throw new EntryRejected("C05_DRIVER");
        }
    }

    static void requireSafeDriverLogging(Function<String, String> property, Supplier<ILoggerFactory> loggerFactory) {
        // These settings can select another backend or load custom Logback configuration.
        if (List.of("mariadb.logging.disable", "mariadb.logging.slf4j.enable", "mariadb.logging.fallback",
                "slf4j.provider", "logback.configurationFile", "logback.ContextSelector",
                "logback.statusListenerClass").stream().anyMatch(name -> property.apply(name) != null)) {
            throw new EntryRejected("C05_LOGGING_CONFIGURATION");
        }
        // Inspect the active levels without modifying application logging.
        if (!(loggerFactory.get() instanceof LoggerContext context) || !context.getTurboFilterList().isEmpty()) {
            throw new EntryRejected("C05_LOGGING_CONFIGURATION");
        }
        var driverLogger = context.getLogger("org.mariadb.jdbc");
        var poolLogger = context.getLogger("com.zaxxer.hikari");
        boolean verbose = driverLogger.isDebugEnabled() || poolLogger.isDebugEnabled()
                || context.getLoggerList().stream().anyMatch(logger ->
                        (logger.getName().startsWith("org.mariadb.jdbc.")
                                || logger.getName().startsWith("com.zaxxer.hikari.")) && logger.isDebugEnabled());
        if (verbose) throw new EntryRejected("C05_LOGGING_CONFIGURATION");
    }

    // For an existing-five resume only: validate and reject every state other than exactly five SUCCESS.
    // The preceding fixed-resource and snapshot verification independently checks each history row.
    static void requireNoPending(Flyway flyway) {
        flyway.validate();
        var info = flyway.info();
        var all = info.all();
        if (info.pending().length != 0 || all.length != 5
                || Arrays.stream(all).anyMatch(item -> item.getState() != MigrationState.SUCCESS)) {
            throw new EntryRejected("C05_RESUME_PENDING_OR_UNEXPECTED_STATE");
        }
    }

    private static EntryResult runC05(ServerExpectation expectation, char[] password, EntryPreparation preparation,
            Terminal terminal) {
        return runC05(expectation, password, preparation, terminal, Target.TEST);
    }

    private static EntryResult runC05(ServerExpectation expectation, char[] password, EntryPreparation preparation,
            Terminal terminal, Target target) {
        boolean cdIt = target == Target.CD_IT;
        if (cdIt && (expectation.environment() != DatabaseEnvironment.HOME || expectation.resume()
                || !CD_IT_VERSION.equals(expectation.version()) || !CD_IT_DATADIR.equals(expectation.dataDirectory()))) {
            throw new EntryRejected("CD_IT_SERVER_EXPECTATION");
        }
        if (expectation.resume() && !expectation.environment().matchesSchoolServer(expectation.version(),
                expectation.dataDirectory())) throw new EntryRejected("C05_RESUME_SERVER_EXPECTATION");
        // The existing JDBC API consumes a String. Clearing the input array cannot erase that String.
        var input = new MigrationInput(target.user, new String(password), cdIt ? target.user + "@localhost" : C05_ACCOUNT, expectation.version,
                expectation.dataDirectory, C05_SQL_MODES, preparation.driver);
        Arrays.fill(password, '\0');
        var environment = expectation.environment();
        MigrationSafetyValidator.checkInput(target, cdIt ? target.url() : environment.url("test"), input.username, input.password, environment);
        var request = new ConnectionRequest(cdIt ? "cd_it" : "test", target.schema, input, environment);
        EntryResult[] result = new EntryResult[1];
        Consumer<DataSource> operation = source -> {
            try {
                var flyway = atStage(Stage.C05_FLYWAY_SETUP, source,
                        () -> createFlyway(target, source, preparation.resources, true));
                var verification = preparation.verification;
                class FlywayBackend implements C05MigrationVerification.Backend {
                    private boolean t07;

                    @Override public void requireEmpty() {
                        atStage(Stage.C05_T06_PRECHECK, source, () -> {
                            verification.requireEmpty(source);
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            return null;
                        });
                    }
                    @Override public int migrate() {
                        var stage = t07 ? Stage.C05_T07_MIGRATE : Stage.C05_T06_MIGRATE;
                        return atStage(stage, source, () -> {
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            var migration = flyway.migrate();
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            if (!migration.success) {
                                DatabaseConnectionFactory.stopC05AfterLibraryFailure(source);
                                throw new EntryRejected(stage.name());
                            }
                            return migration.migrationsExecuted;
                        });
                    }
                    @Override public C05MigrationVerification.Snapshot snapshot() {
                        return atStage(t07 ? Stage.C05_T07_SNAPSHOT : Stage.C05_T06_SNAPSHOT, source, () -> {
                            var snapshot = verification.read(source, environment);
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            return snapshot;
                        });
                    }
                    @Override public void requireNoPending() {
                        atStage(Stage.C05_RESUME_PENDING_CHECK, source, () -> {
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            FoundationMigrationTool.requireNoPending(flyway);
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            return null;
                        });
                    }
                    @Override public void validate() {
                        atStage(Stage.C05_T07_VALIDATE, source, () -> {
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            flyway.validate();
                            DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                            return null;
                        });
                    }
                }
                var backend = new FlywayBackend();
                var run = verification.new Run(backend);
                int first = expectation.resume() ? run.resumeExisting(true) : run.t06();
                String t07Confirmation = cdIt ? CD_IT_T07 : environment == DatabaseEnvironment.SCHOOL ? SCHOOL_T07 : T07_CONFIRMATION;
                String approval = atStage(Stage.C05_T07_APPROVAL, source, () -> {
                    DatabaseConnectionFactory.requireC05MigrationHealthy(source);
                    return terminal.line("T06 checks passed. Enter " + t07Confirmation
                            + " to run T07, or press Enter to finish: ");
                });
                backend.t07 = t07Confirmation.equals(approval);
                Integer second = backend.t07 ? run.t07(true) : null;
                result[0] = new EntryResult(first, second);
            } catch (RuntimeException failure) {
                DatabaseConnectionFactory.stopC05Migration(source);
                throw failure;
            }
        };
        var diagnostics = new DatabaseConnectionFactory.C05Diagnostics[1];
        try {
            DatabaseConnectionFactory.withMigrationSource(request, operation, captured -> diagnostics[0] = captured);
        } catch (RuntimeException failure) {
            boolean trusted = failure instanceof EntryRejected || failure instanceof C05MigrationVerification.Rejected
                    || failure instanceof DatabaseConnectionFactory.C05SourceFailure;
            String code = trusted ? failure.getMessage() : "C05_ENTRY_STOPPED";
            var captured = diagnostics[0];
            if (captured != null && captured.firstFailure() != null) {
                code += " " + captured.firstFailure();
            }
            if (captured != null && captured.cleanupFailed()
                    && !(failure instanceof DatabaseConnectionFactory.C05SourceFailure source && source.shutdownFailed())) {
                code += " C05_SOURCE_SHUTDOWN";
            }
            throw new EntryRejected(code);
        }
        return result[0];
    }

    // An independent fixed refusal; even valid input cannot invoke the supplied backend.
    static void execute(String mode, String target, Runnable backend) {
        MigrationSafetyValidator.mode(mode);
        MigrationSafetyValidator.target(target);
        throw MigrationSafetyValidator.rejected("MIGRATION_NOT_APPROVED");
    }

    // Internal path for injected fixtures. Both paths reuse the fixed source and Flyway configuration.
    static void executeVerified(String mode, String target, MigrationInput input) {
        executeVerified(mode, target, input, VerifiedMigrationResourceProvider::fromApplicationArtifact,
                FoundationMigrationTool::runFlyway);
    }

    record MigrationInput(String username, String password, String account, String version,
            String dataDirectory, Set<String> sqlModes, Driver driver) {
        MigrationInput {
            sqlModes = sqlModes == null ? Set.of() : Set.copyOf(sqlModes);
        }
        @Override public String toString() { return "MigrationInput"; }
    }

    @FunctionalInterface
    interface MigrationOperation {
        void run(MigrationSafetyValidator.Mode mode, Target target, DataSource source,
                VerifiedMigrationResourceProvider resources);
    }

    static void executeVerified(String mode, String target, MigrationInput input,
            Supplier<VerifiedMigrationResourceProvider> inventory, MigrationOperation backend) {
        var operation = MigrationSafetyValidator.mode(mode);
        var destination = MigrationSafetyValidator.target(target);
        if (destination == Target.CD_IT) throw MigrationSafetyValidator.rejected("MIGRATION_TARGET_NOT_APPROVED");
        if (input == null || inventory == null || backend == null) {
            throw MigrationSafetyValidator.rejected("MIGRATION_CONFIGURATION_INVALID");
        }
        MigrationSafetyValidator.checkInput(destination, destination.url(), input.username(), input.password());
        try {
            var resources = inventory.get();
            if (resources == null) {
                throw MigrationSafetyValidator.rejected("MIGRATION_RESOURCE_VERIFICATION_FAILED");
            }
            var request = new ConnectionRequest(target, destination.schema, input);
            DatabaseConnectionFactory.withMigrationSource(request, source ->
                    backend.run(operation, destination, source, resources));
        } catch (RuntimeException failure) {
            throw MigrationSafetyValidator.rejected("MIGRATION_FAILED");
        }
    }

    public static final class ConnectionRequest {
        private final String profile;
        private final String schema;
        private final MigrationInput input;
        private final DatabaseEnvironment environment;

        private ConnectionRequest(String profile, String schema, MigrationInput input) {
            this(profile, schema, input, DatabaseEnvironment.HOME);
        }

        private ConnectionRequest(String profile, String schema, MigrationInput input, DatabaseEnvironment environment) {
            this.profile = profile;
            this.schema = schema;
            this.input = input;
            this.environment = environment;
        }

        public DatabaseEnvironment environment() { return environment; }
        public String profile() { return profile; }
        public String schema() { return schema; }
        public String username() { return input.username(); }
        public String password() { return input.password(); }
        public String account() { return input.account(); }
        public String version() { return input.version(); }
        public String dataDirectory() { return input.dataDirectory(); }
        public Set<String> sqlModes() { return input.sqlModes(); }
        public Driver driver() { return input.driver(); }
    }

    private static void runFlyway(MigrationSafetyValidator.Mode operation, Target target, DataSource source,
            VerifiedMigrationResourceProvider resources) {
        var flyway = createFlyway(target, source, resources, false);
        switch (operation) {
            case MIGRATE -> flyway.migrate();
            case VALIDATE -> flyway.validate();
        }
    }

    private static Flyway createFlyway(Target target, DataSource source,
            VerifiedMigrationResourceProvider resources, boolean c05) {
        var configuration = Flyway.configure(FoundationMigrationTool.class.getClassLoader());
        applyFixedSettings(configuration, target);
        configuration.resourceProvider(resources);
        configuration.javaMigrationClassProvider(List::of);
        configuration.javaMigrations();
        configuration.callbacks(new Callback[0]);
        configuration.dataSource(source);
        if (c05) applyC05Logging(configuration);
        return configuration.load();
    }

    static void applyC05Logging(FluentConfiguration configuration) {
        configuration.loggers(C05LogCreator.class.getName());
    }

    /** Explicit Flyway log provider for the standalone C05 command. */
    public static final class C05LogCreator implements LogCreator {
        @Override public Log createLogger(Class<?> type) {
            return MultiLogCreator.empty().createLogger(type);
        }
    }

    // Configure only a supplied object. Never load Flyway or supply a DataSource here.
    static void applyFixedSettings(FluentConfiguration config, Target target) {
        if (config == null || target == null) {
            throw MigrationSafetyValidator.rejected("MIGRATION_CONFIGURATION_INVALID");
        }
        try {
            config.createSchemas(false);
            config.cleanDisabled(true);
            config.baselineOnMigrate(false);
            config.validateOnMigrate(true);
            config.failOnMissingLocations(true);
            config.outOfOrder(false);
            config.encoding(StandardCharsets.UTF_8);
            config.detectEncoding(false);
            config.locations(MigrationSafetyValidator.LOCATION);
            config.defaultSchema(target.schema);
            config.schemas(target.schema);
            config.table("flyway_schema_history");
            config.placeholderReplacement(false);
            config.skipDefaultCallbacks(true);
            config.connectRetries(0);
            config.validateMigrationNaming(true);
        } catch (RuntimeException ex) {
            throw MigrationSafetyValidator.rejected("MIGRATION_CONFIGURATION_FAILED");
        }
    }
}
