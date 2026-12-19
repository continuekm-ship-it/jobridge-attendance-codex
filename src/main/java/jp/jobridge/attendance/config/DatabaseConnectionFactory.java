package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Properties;
import java.util.Set;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jp.jobridge.attendance.config.ValidatingDataSource.C05Jdbc;
import jp.jobridge.attendance.config.ValidatingDataSource.C05Kind;
import jp.jobridge.attendance.config.ValidatingDataSource.C05Phase;
import jp.jobridge.attendance.config.ValidatingDataSource.C05Reason;
import jp.jobridge.attendance.config.ValidatingDataSource.C05Sql;
import jp.jobridge.attendance.config.migration.FoundationMigrationTool.ConnectionRequest;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import org.springframework.core.env.Environment;

/** Fixed runtime refusal and pool assembly for separately scoped callers. */
public final class DatabaseConnectionFactory {
    static final int CONNECT_TIMEOUT_SECONDS = 3;
    private static final int CONNECT_TIMEOUT_MILLIS = CONNECT_TIMEOUT_SECONDS * 1000;
    static final DatabaseSessionValidator.Expected IMP02_CD_EXPECTED = DatabaseSessionValidator.cdExpected(false);

    private DatabaseConnectionFactory() { }

    static void requireDatabaseFree(Environment environment) {
        String[] profiles = environment.getActiveProfiles();
        if (!(profiles.length == 0 || (profiles.length == 1 && "unit".equals(profiles[0])))) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
        }
    }

    // 生成関数は現在決して呼ばない。環境変数・profile等による解除経路を設けない。
    static Connection openApprovedConnection(Supplier<Connection> creator) {
        throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
    }

    // 接続先・資格情報は設定しない。HikariDataSourceは生成しない。
    static HikariConfig prepareConfiguration() {
        // HikariConfigの外部設定ファイル読み込みを許可しない。
        if (System.getProperty("hikaricp.configurationFile") != null) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.FORBIDDEN_SETTING);
        }
        var config = new HikariConfig();
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(CONNECT_TIMEOUT_MILLIS);
        config.setValidationTimeout(1000);
        config.setIdleTimeout(600000);
        config.setMaxLifetime(1800000);
        config.setTransactionIsolation("TRANSACTION_REPEATABLE_READ");
        config.setAutoCommit(true);
        config.setRegisterMbeans(false);
        config.setAllowPoolSuspension(false);
        // Keep driver options separate from the fixed URL.
        config.addDataSourceProperty("connectTimeout", Integer.toString(CONNECT_TIMEOUT_MILLIS));
        config.addDataSourceProperty("socketTimeout", "10000");
        config.addDataSourceProperty("allowMultiQueries", "false");
        config.addDataSourceProperty("allowLocalInfile", "false");
        config.addDataSourceProperty("createDatabaseIfNotExist", "false");
        config.addDataSourceProperty("permitRedirect", "false");
        config.addDataSourceProperty("transactionReplay", "false");
        config.addDataSourceProperty("dumpQueriesOnException", "false");
        return config;
    }

    // No production entry point supplies a Driver or environment expectations.
    /** QR-IMPL21: pool of the separately approved local-integration entry only. Fixed URL / account / expectation; the approved operations are the union catalog.
     * Nothing in the normal application path calls this; the default {@link ApprovedJdbcOperations#APPLICATION} catalog stays empty. */
    static ValidatingDataSource prepareLocalIntegrationPool(String password, Driver driver) {
        return prepareLocalIntegrationPool(password, driver, LocalIntegrationTarget.HOME_PROFILE);
    }

    static ValidatingDataSource prepareLocalIntegrationPool(String password, Driver driver, LocalIntegrationTarget.Profile profile) {
        LocalIntegrationTarget.validate(password);
        if (driver == null || profile == null) throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INVALID_EXPECTATION);
        return assemblePool(profile.url(), LocalIntegrationTarget.APP, password, LocalIntegrationTarget.expected(profile), driver,
                new ValidatingDataSource.Stop(), false, true, LocalIntegrationCatalog.catalog());
    }

    static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver) {
        return preparePool(profile, username, password, expected, driver, false);
    }

    public static final class C05SourceFailure extends IllegalStateException {
        enum Phase { C05_SOURCE_PREPARE, C05_INITIAL_LOAN, C05_SOURCE_STOPPED, C05_SOURCE_SHUTDOWN }
        private final Phase phase;

        C05SourceFailure(Phase phase) {
            super(phase.name(), null);
            this.phase = phase;
        }

        public boolean shutdownFailed() { return phase == Phase.C05_SOURCE_SHUTDOWN; }
    }

    public record C05Diagnostics(String firstFailure, boolean cleanupFailed) { }

    /** Consumes a request that only the fixed-refusal migration tool can mint internally. */
    public static void withMigrationSource(ConnectionRequest request, Consumer<DataSource> operation) {
        withMigrationSource(request, operation, ignored -> { });
    }

    public static void withMigrationSource(ConnectionRequest request, Consumer<DataSource> operation,
            Consumer<C05Diagnostics> diagnostics) {
        if (request == null || operation == null) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
        }
        var expected = new DatabaseSessionValidator.Expected(request.version(), request.schema(),
                request.account(), request.dataDirectory(), request.sqlModes(), request.environment());
        boolean c05 = isC05(request.profile(), request.account());
        ValidatingDataSource prepared;
        try {
            prepared = preparePool(request.profile(), request.username(), request.password(),
                    expected, request.driver(), true);
        } catch (RuntimeException failure) {
            if (c05) {
                var first = new ValidatingDataSource.C05Failure(C05Phase.PREPARATION, C05Kind.CONTROL, C05Jdbc.OTHER,
                        C05Sql.NONE, C05Reason.SOURCE_REJECTED, null, null);
                diagnostics.accept(new C05Diagnostics(first.code(), false));
                throw new C05SourceFailure(C05SourceFailure.Phase.C05_SOURCE_PREPARE);
            }
            throw failure;
        }
        try (var source = prepared) {
            try (var connection = source.getConnection()) {
                if (connection.isClosed()) {
                    if (c05) source.rejectInitialLoan();
                    throw new SQLException("DATABASE_CONNECTION_REJECTED");
                }
            } catch (SQLException | RuntimeException failure) {
                if (c05) throw new C05SourceFailure(C05SourceFailure.Phase.C05_INITIAL_LOAN);
                throw failure;
            }
            operation.accept(source);
            if (c05) source.requireMigrationHealthy();
        } catch (SQLException failure) {
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INSPECTION_FAILED);
        } finally {
            if (c05) {
                var first = prepared.firstMigrationFailure();
                diagnostics.accept(new C05Diagnostics(first == null ? null : first.code(),
                        prepared.migrationCleanupFailed()));
            }
        }
    }

    public static void requireC05MigrationHealthy(DataSource source) {
        if (!(source instanceof ValidatingDataSource guarded)) {
            throw new IllegalStateException("C05_MIGRATION_STOPPED");
        }
        guarded.requireMigrationHealthy();
    }

    public static void stopC05Migration(DataSource source) {
        if (source instanceof ValidatingDataSource guarded) guarded.stopMigration();
    }

    public static void stopC05AfterLibraryFailure(DataSource source) {
        if (source instanceof ValidatingDataSource guarded) guarded.stopAfterLibraryFailure();
    }

    static boolean isC05(String profile, String account) {
        return ("test".equals(profile) && "jobridge_test_migrator@localhost".equals(account))
                || ("cd_it".equals(profile) && "jobridge_cd_it_migrator@localhost".equals(account));
    }

    private static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, boolean migration) {
        return preparePool(profile, username, password, expected, driver, migration, new ValidatingDataSource.Stop());
    }

    static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, ValidatingDataSource.Stop stop) {
        return preparePool(profile, username, password, expected, driver, false, stop);
    }

    static Imp02CdBusiness prepareImp02CdBusiness(String password, Driver driver, Clock clock) {
        java.util.Objects.requireNonNull(clock);
        return new Imp02CdBusiness(prepareImp02CdPool(password, driver, false, StaffManagementSql.imp02CdBusinessCatalog()),
                clock);
    }

    /** The business callers get repository operations and never borrow a JDBC handle. */
    static final class Imp02CdBusiness implements AutoCloseable {
        private final ValidatingDataSource source;
        private final StaffJdbcRepository repository;

        private Imp02CdBusiness(ValidatingDataSource source, Clock clock) {
            this.source = source;
            repository = new StaffJdbcRepository(source, clock);
        }

        StaffRepository staff() { return repository; }
        AuthenticationStateRepository authentication() { return repository; }
        StaffManagementRepository management() { return repository; }

        StaffJdbcRepository checkedRepository() throws SQLException {
            checkConnection();
            requireHealthy();
            return repository;
        }

        void checkConnection() throws SQLException {
            try (var loan = source.getConnection()) {
                if (loan.isClosed()) throw new SQLException("DATABASE_CONNECTION_REJECTED");
            }
        }

        void requireHealthy() {
            try {
                source.requireMigrationHealthy();
            } catch (IllegalStateException failure) {
                throw new IllegalStateException("IMP02CD_SOURCE_STOPPED");
            }
        }

        @Override public void close() {
            try {
                source.close();
            } finally {
                // A failed eviction can already have closed the source and consumed the shutdown exception.
                if (source.migrationCleanupFailed()) throw new Imp02CdCleanupFailure();
            }
        }
    }

    static final class Imp02CdCleanupFailure extends IllegalStateException {
        Imp02CdCleanupFailure() { super("IMP02CD_CONNECTION_CLEANUP_FAILED"); }
    }

    enum Imp02CdCleanup { NOT_OPENED, VERIFIED, FAILED }

    record Imp02CdBootstrapResult(Status transaction, Imp02CdCleanup cleanup) {
        Status status() {
            return cleanup == Imp02CdCleanup.FAILED && (transaction == Status.SUCCESS || transaction == Status.DENIED)
                    ? Status.COMMITTED_UNSAFE : transaction;
        }
    }

    static Imp02CdBootstrapResult initializeImp02CdAdministrator(String password, Driver driver, String login, String name,
            String hash, Clock clock) {
        ValidatingDataSource source;
        try {
            source = prepareImp02CdPool(password, driver, false, StaffManagementSql.imp02CdBootstrapCatalog());
        } catch (RuntimeException failure) {
            return new Imp02CdBootstrapResult(Status.NOT_STARTED, Imp02CdCleanup.NOT_OPENED);
        }
        Status transaction = Status.NOT_STARTED;
        Imp02CdCleanup cleanup = Imp02CdCleanup.VERIFIED;
        try {
            var repository = new StaffJdbcRepository(source, clock);
            var requested = clock.instant();
            transaction = Status.COMMIT_UNKNOWN;
            transaction = repository.initializeFirstAdministrator(login, name, hash, requested);
        } catch (RuntimeException failure) {
            // Retain the status reached before the unexpected failure.
        } finally {
            try {
                source.close();
            } catch (RuntimeException failure) {
                cleanup = Imp02CdCleanup.FAILED;
            }
        }
        // Cleanup may have failed before close(), including during a failed physical connection validation.
        if (source.migrationCleanupFailed()) cleanup = Imp02CdCleanup.FAILED;
        return new Imp02CdBootstrapResult(transaction, cleanup);
    }

    static final String CD_VERIFY_STAFF = "SELECT id,login_id,name,role,is_active,must_change_password,"
            + "failed_login_count,locked_until_epoch_ms,auth_version,version FROM staff WHERE login_id=?";
    static final String CD_VERIFY_STAFF_COUNT = "SELECT COUNT(*) FROM staff";
    static final String CD_VERIFY_ADMIN_COUNT = "SELECT COUNT(*) FROM staff WHERE role='ADMIN' AND is_active=1";
    static final String CD_VERIFY_AUDIT_COUNT = "SELECT COUNT(*) FROM operation_logs";
    static final String CD_VERIFY_WATERMARK = "SELECT COALESCE(MAX(id),0) FROM operation_logs";
    static final String CD_VERIFY_AUDIT = "SELECT id,operation_type,result,reason_code FROM operation_logs"
            + " WHERE id>? AND ((target_type='STAFF' AND target_id=?)"
            + " OR (target_type IS NULL AND actor_type='STAFF' AND actor_id=?)) ORDER BY id LIMIT 33";

    static ValidatingDataSource prepareImp02CdVerifier(String password, Driver driver) {
        var login = new ApprovedJdbcOperations.Parameter("setString", String.class,
                value -> ((String) value).matches("cd-[a-z0-9]{1,24}-(admin|peer|worker|created|initial-alt)"));
        var watermark = new ApprovedJdbcOperations.Parameter("setLong", Long.class, value -> (long) value >= 0);
        var actorId = new ApprovedJdbcOperations.Parameter("setLong", Long.class, value -> (long) value > 0);
        var targetId = new ApprovedJdbcOperations.Parameter("setString", String.class, value -> {
            try { return Long.toString(Long.parseLong((String) value)).equals(value) && Long.parseLong((String) value) > 0; }
            catch (NumberFormatException failure) { return false; }
        });
        var catalog = new ApprovedJdbcOperations(Map.of(
                CD_VERIFY_STAFF, List.of(login), CD_VERIFY_STAFF_COUNT, List.of(), CD_VERIFY_ADMIN_COUNT, List.of(),
                CD_VERIFY_AUDIT_COUNT, List.of(), CD_VERIFY_WATERMARK, List.of(),
                CD_VERIFY_AUDIT, List.of(watermark, targetId, actorId)));
        return prepareImp02CdPool(password, driver, true, catalog);
    }

    static void closeImp02CdVerifier(ValidatingDataSource source) {
        try { source.close(); }
        finally { if (source.migrationCleanupFailed()) throw new Imp02CdCleanupFailure(); }
    }

    private static ValidatingDataSource prepareImp02CdPool(String password, Driver driver, boolean verify,
            ApprovedJdbcOperations operations) {
        String username = verify ? DatabaseConnectionValidator.CD_VERIFY : DatabaseConnectionValidator.CD_APP;
        String url = DatabaseConnectionValidator.CD_URL;
        DatabaseConnectionValidator.validateCdConnection(url, username, password, verify);
        if (driver == null) throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INVALID_EXPECTATION);
        return assemblePool(url, username, password, DatabaseSessionValidator.cdExpected(verify), driver,
                new ValidatingDataSource.Stop(), false, true, operations);
    }

    static ValidatingDataSource preparePool(String profile, String username, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, boolean migration, ValidatingDataSource.Stop stop) {
        boolean cdIt = "cd_it".equals(profile);
        if (!"dev".equals(profile) && !"test".equals(profile) && !cdIt) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.INVALID_PROFILE);
        }
        if (expected == null || expected.environment() == null) {
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INVALID_EXPECTATION);
        }
        var environment = expected.environment();
        if (cdIt && (!migration || environment != DatabaseEnvironment.HOME
                || !expected.equals(DatabaseSessionValidator.cdItMigrationExpected()))) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
        }
        if (environment == DatabaseEnvironment.SCHOOL && (!migration || !"test".equals(profile)
                || !environment.matchesSchoolServer(expected.version(), expected.dataDirectory())
                || !"jobridge_test_migrator@localhost".equals(expected.account()))) {
            throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.POLICY_UNAPPROVED);
        }
        String schema = cdIt ? "jobridge_attendance_cd_it" : "jobridge_attendance_" + profile;
        String accountBase = "jobridge_" + profile;
        String principal = accountBase + (migration ? "_migrator" : "_app");
        String url = cdIt ? "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_cd_it" : environment.url(profile);
        var allowed = new DatabaseConnectionValidator.AllowedConnection(
                url, principal, accountBase + (migration ? "_app" : "_migrator"));
        if (cdIt) {
            if (password == null || password.isBlank()) {
                throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.MISSING_CONNECTION_SETTING);
            }
            if (!principal.equals(username)) {
                throw new DatabaseConnectionValidator.Rejected(DatabaseConnectionValidator.Reason.USERNAME_NOT_ALLOWED);
            }
        } else DatabaseConnectionValidator.validateConnection(allowed, url, username, password, environment);
        if (expected == null || driver == null || !schema.equals(expected.schema())
                || expected.account() == null
                || !(cdIt ? "jobridge_cd_it_migrator@localhost".equals(expected.account())
                        : expected.account().matches(principal + "@[A-Za-z0-9][A-Za-z0-9.:-]*"))
                || expected.version() == null || expected.version().isBlank()
                || expected.dataDirectory() == null || expected.dataDirectory().isBlank()
                || !DatabaseSessionValidator.SQL_MODES.equals(expected.sqlModes())) {
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INVALID_EXPECTATION);
        }

        return assemblePool(url, principal, password, expected, driver, stop,
                migration && isC05(profile, expected.account()), false, migration ? null : ApprovedJdbcOperations.APPLICATION);
    }

    private static ValidatingDataSource assemblePool(String url, String principal, String password,
            DatabaseSessionValidator.Expected expected, Driver driver, ValidatingDataSource.Stop stop,
            boolean c05, boolean dedicated, ApprovedJdbcOperations operations) {
        HikariConfig config = prepareConfiguration();
        if (dedicated) {
            config.setMaximumPoolSize(2);
            config.setMinimumIdle(0);
            // The first loan performs validation; Hikari need not open and discard a startup connection.
            config.setInitializationFailTimeout(-1);
        }
        boolean trackPhysical = c05 || dedicated;
        MigrationPhysical migrationPhysical = trackPhysical ? new MigrationPhysical(stop) : null;
        Properties driverProperties = new Properties();
        driverProperties.putAll(config.getDataSourceProperties());
        driverProperties.setProperty("user", principal);
        driverProperties.setProperty("password", password);
        config.getDataSourceProperties().clear();
        var physical = new ValidatingDataSource(
                () -> migrationPhysical == null ? initializePhysical(driver, url, driverProperties, expected, stop, null)
                        : migrationPhysical.open(driver, url, driverProperties, expected),
                expected, connection -> { }, () -> { }, false, null, stop, trackPhysical);
        config.setDataSource(physical);
        // Lazy construction permits cleanup even when pool startup subsequently fails.
        var pool = new HikariDataSource();
        config.copyStateTo(pool);
        Runnable shutdown = trackPhysical ? () -> {
            try {
                migrationPhysical.shutdown(pool);
            } catch (C05SourceFailure failure) {
                if (c05) throw failure;
                if (failure.shutdownFailed()) throw new Imp02CdCleanupFailure();
            } finally {
                driverProperties.remove("password");
            }
        } : pool::close;
        Consumer<Connection> evict = !dedicated ? pool::evictConnection : ignored -> {
            stop.migrationFailed();
            // Mark borrowed entries before their logical close. Immediate owner eviction
            // detaches the pool entry before Hikari can finish resetting the borrowed proxy.
            pool.getHikariPoolMXBean().softEvictConnections();
        };
        // Reuse the existing stop-on-inspection-failure mode. A non-null catalog still selects
        // business JDBC guards and transactions, including for the isolated bootstrap catalog.
        return new ValidatingDataSource(pool::getConnection, expected,
                evict, shutdown, true, operations, stop, trackPhysical);
    }

    private static Connection initializePhysical(Driver driver, String url, Properties properties,
            DatabaseSessionValidator.Expected expected, ValidatingDataSource.Stop stop,
            Set<Connection> migrationPhysical) throws SQLException {
        Connection connection;
        try (var connect = stop.admit(ValidatingDataSource.Stop.Admission.CONNECT)) {
            var arguments = (Properties) properties.clone();
            if (migrationPhysical == null) {
                connect.delegate();
                connection = driver.connect(url, arguments);
            } else {
                connect.delegateMigration();
                try {
                    connection = driver.connect(url, arguments);
                    if (connection == null) {
                        stop.migrationFailed(C05Phase.PHYSICAL_CONNECT, C05Kind.CONTROL, C05Jdbc.CONNECT,
                                C05Sql.NONE, C05Reason.NULL_CONNECTION);
                        throw new SQLException("C05_MIGRATION_PHYSICAL");
                    }
                    migrationPhysical.add(connection);
                } catch (SQLException | RuntimeException failure) {
                    stop.migrationFailure(C05Phase.PHYSICAL_CONNECT, C05Jdbc.CONNECT, C05Sql.NONE, failure);
                    throw new SQLException("C05_MIGRATION_PHYSICAL");
                } finally {
                    arguments.remove("password");
                }
            }
        }
        // Initialization is separately admitted, so a stopped connect cannot start it.
        try (var initialization = stop.admit()) {
            if (migrationPhysical == null) initialization.delegate();
            else initialization.delegateMigration();
            var validator = new DatabaseSessionValidator();
            if (migrationPhysical == null) {
                validator.initialize(connection, expected);
                return connection;
            }
            validator.initialize(connection, expected, stop::beginMigrationJdbc);
            stop.beginMigrationJdbc();
            return ValidatingDataSource.migrationPhysicalGuard(connection, stop);
        } catch (SQLException | RuntimeException failure) {
            // Refill can cross retirement between JDBC calls. Still close the unadmitted connection.
            boolean retired = ValidatingDataSource.Stop.isRetirementCancellation(failure);
            if (migrationPhysical != null && !retired) stop.migrationFailure(C05Phase.PHYSICAL_INITIALIZE,
                    C05Jdbc.GET_CONNECTION, C05Sql.SESSION_CHECK, failure);
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException | RuntimeException closeFailure) {
                    if (migrationPhysical != null) stop.migrationFailure(C05Phase.RETURN, C05Jdbc.CLOSE,
                            C05Sql.NONE, closeFailure);
                    stop.physicalCloseFailed(failure);
                    throw stop.rejection();
                }
            }
            if (retired) throw stop.rejection();
            if (migrationPhysical != null) throw new SQLException("C05_MIGRATION_INITIALIZATION");
            throw failure;
        }
    }

    private static final class MigrationPhysical {
        private final Set<Connection> physical = Collections.synchronizedSet(
                Collections.newSetFromMap(new IdentityHashMap<>()));
        private final AtomicInteger opening = new AtomicInteger();
        private final ValidatingDataSource.Stop stop;

        MigrationPhysical(ValidatingDataSource.Stop stop) { this.stop = stop; }

        Connection open(Driver driver, String url, Properties properties, DatabaseSessionValidator.Expected expected)
                throws SQLException {
            opening.incrementAndGet();
            try {
                return initializePhysical(driver, url, properties, expected, stop, physical);
            } finally {
                opening.decrementAndGet();
            }
        }

        void shutdown(HikariDataSource pool) {
            stop.retireMigration();
            boolean failed = false;
            try {
                pool.close();
            } catch (RuntimeException failure) {
                failed = true;
            }
            failed |= opening.get() != 0;
            List<Connection> tracked;
            synchronized (physical) {
                tracked = List.copyOf(physical);
            }
            for (Connection connection : tracked) {
                try {
                    if (!connection.isClosed()) connection.close();
                    if (!connection.isClosed()) failed = true;
                } catch (SQLException | RuntimeException failure) {
                    failed = true;
                    stop.migrationFailure(C05Phase.SHUTDOWN, C05Jdbc.CLOSE, C05Sql.NONE, failure);
                }
            }
            if (failed) {
                stop.migrationFailed(C05Phase.SHUTDOWN, C05Kind.CONTROL, C05Jdbc.CLOSE, C05Sql.NONE,
                        C05Reason.CLEANUP_FAILED);
                stop.releaseFailed();
            }
            if (stop.releaseFailure()) throw new C05SourceFailure(C05SourceFailure.Phase.C05_SOURCE_SHUTDOWN);
            if (stop.stopped()) throw new C05SourceFailure(C05SourceFailure.Phase.C05_SOURCE_STOPPED);
        }
    }

    // 未プールの候補接続に対する検証・失敗時解放。現段階では偽接続の試験からのみ呼ぶ。
    // 実プールへの組込時には物理接続の生成・貸出・evictの保証を別途検証する。
    static Connection validateCandidate(Connection candidate, DatabaseSessionValidator.Expected expected) {
        try {
            new DatabaseSessionValidator().validate(candidate, expected);
            return candidate;
        } catch (RuntimeException exception) {
            if (candidate != null) {
                try { candidate.close(); }
                catch (SQLException | RuntimeException closeFailure) {
                    throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.CONNECTION_RELEASE_FAILED);
                }
            }
            if (exception instanceof DatabaseSessionValidator.Rejected rejected) { throw rejected; }
            throw new DatabaseSessionValidator.Rejected(DatabaseSessionValidator.Reason.INSPECTION_FAILED);
        }
    }
}
