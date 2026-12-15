package jp.jobridge.attendance.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.Blob;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.Clob;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.NClob;
import java.sql.Ref;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.ParameterMetaData;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLXML;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Private adapter used at both connection boundaries. */
final class ValidatingDataSource extends AbstractDataSource implements AutoCloseable {
    @FunctionalInterface
    interface Open {
        Connection get() throws SQLException;
    }

    private final Open open;
    private final DatabaseSessionValidator.Expected expected;
    private final Consumer<Connection> evict;
    private final Runnable shutdown;
    private final boolean protectLoan;
    private final ApprovedJdbcOperations operations;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Stop stop;
    private final boolean c05Migration;
    private final Set<MigrationLoan> migrationLoans = ConcurrentHashMap.newKeySet();

    enum C05Phase { PREPARATION, PHYSICAL_CONNECT, PHYSICAL_INITIALIZE, PHYSICAL_JDBC, LOAN, LOAN_JDBC,
        HEALTH, RETURN, FLYWAY, ENTRY, SHUTDOWN }
    enum C05Kind { CONTROL, DRIVER_SQL, DRIVER_RUNTIME, LIBRARY_INTERNAL }
    enum C05Jdbc {
        CONNECT, GET_CONNECTION, METADATA, IS_VALID, CLOSE, ABORT, IS_CLOSED, CREATE_STATEMENT, PREPARE_STATEMENT,
        EXECUTE, EXECUTE_QUERY, EXECUTE_UPDATE, EXECUTE_BATCH, GET_RESULT_SET, GET_MORE_RESULTS, GET_UPDATE_COUNT,
        GET_WARNINGS, RESULT_NEXT, RESULT_READ, BIND, AUTOCOMMIT, COMMIT, ROLLBACK, SET_CATALOG,
        SET_QUERY_TIMEOUT, SESSION_STATE, SESSION_CHANGE, OTHER
    }
    enum C05Sql { NONE, SESSION_CHECK, SCHEMA_METADATA, HISTORY_READ, HISTORY_CREATE, HISTORY_INDEX, HISTORY_WRITE,
        HISTORY_LOCK, NAMED_LOCK_ACQUIRE, NAMED_LOCK_RELEASE, WSREP_CHECK, DDL, OTHER }
    enum C05Reason {
        NULL_CONNECTION, SOURCE_REJECTED, SOURCE_UNHEALTHY, DRIVER_EXCEPTION, CALLBACK_FAILED,
        LOAN_CLOSED, SOURCE_CLOSED, TRANSACTION_ENDED, TRANSACTION_UNRESOLVED, TRANSACTION_STATE,
        RETURN_STATE, RETURN_OPEN, CATALOG, ROLLBACK, SESSION_CHANGE, QUERY_TIMEOUT, LOCK_CALL, LOCK_PARAMETER,
        LOCK_RESULT, LOCK_RESULT_CLOSED, CALLABLE, UNSUPPORTED_VALUE, WARNING_VALUE, CLEANUP_FAILED,
        WSREP_ON, WSREP_VALUE, WSREP_RESULT
    }

    record C05Failure(C05Phase phase, C05Kind kind, C05Jdbc jdbc, C05Sql sql, Enum<?> reason,
            String state, Integer vendor) {
        String code() {
            return "C05_FIRST phase=" + phase.name() + " kind=" + kind.name() + " jdbc=" + jdbc.name()
                    + " sql=" + sql.name() + " reason=" + reason.name()
                    + (reason == C05Reason.WARNING_VALUE ? " value=SQL_WARNING"
                            : reason == C05Reason.UNSUPPORTED_VALUE ? " value=UNSUPPORTED" : "")
                    + (state == null ? "" : " state=" + state)
                    + (vendor == null ? "" : " vendor=" + vendor);
        }
    }

    private static final class MigrationRejected extends SQLException {
        private final C05Reason reason;

        MigrationRejected(C05Reason reason) {
            super("C05_MIGRATION_CONTROL");
            this.reason = reason;
        }
    }

    static final class Stop {
        enum Admission { CONNECT, HANDOFF, OTHER }

        static final class Retired extends SQLException {
            Retired() { super("C05_MIGRATION_CLOSING"); }
        }

        static boolean isRetirementCancellation(Throwable failure) {
            return failure instanceof Retired
                    || failure instanceof DatabaseSessionValidator.Rejected rejected && rejected.retired();
        }
        private String reason;
        private boolean retiring;
        private boolean releaseFailure;
        private C05Failure firstMigrationFailure;
        private int pending;
        private final Consumer<Admission> onAdmission;

        Stop() { this(null); }
        Stop(Consumer<Admission> onAdmission) { this.onAdmission = onAdmission; }

        synchronized void physicalCloseFailed(Throwable failure) {
            String phase = failure instanceof DatabaseSessionValidator.Rejected
                    ? failure.getMessage() : "INSPECTION_FAILED";
            releaseFailure = true;
            stop("DATABASE_PHYSICAL_CLOSE_FAILED:" + phase);
        }

        synchronized void releaseFailed() {
            releaseFailure = true;
            stop("DATABASE_CONNECTION_RELEASE_FAILED");
        }
        synchronized boolean releaseFailure() { return releaseFailure; }
        void migrationFailed() {
            migrationFailed(C05Phase.HEALTH, C05Kind.CONTROL, C05Jdbc.OTHER, C05Sql.NONE, C05Reason.SOURCE_UNHEALTHY);
        }
        synchronized void migrationFailed(C05Phase phase, C05Kind kind, C05Jdbc jdbc, C05Sql sql, Enum<?> detail) {
            migrationFailed(new C05Failure(phase, kind, jdbc, sql, detail, null, null));
        }

        void migrationFailure(C05Phase phase, C05Jdbc jdbc, C05Sql sql, Throwable failure) {
            if (failure instanceof DatabaseSessionValidator.Rejected rejected) {
                var attempted = rejected.jdbc() == null ? jdbc : rejected.jdbc();
                migrationFailed(new C05Failure(phase, rejected.jdbcKind(), attempted, C05Sql.SESSION_CHECK, rejected.reason(),
                        rejected.sqlState(), rejected.vendorCode()));
            } else if (failure instanceof MigrationRejected rejected) {
                migrationFailed(phase, C05Kind.CONTROL, jdbc, sql, rejected.reason);
            } else if (failure instanceof SQLException exception) {
                migrationFailed(new C05Failure(phase, C05Kind.DRIVER_SQL, jdbc, sql, C05Reason.DRIVER_EXCEPTION,
                        diagnosticState(exception), diagnosticVendor(exception)));
            } else {
                migrationFailed(phase, C05Kind.DRIVER_RUNTIME, jdbc, sql, C05Reason.DRIVER_EXCEPTION);
            }
        }

        private synchronized void migrationFailed(C05Failure failure) {
            noteMigrationFailure(failure);
            stop("C05_MIGRATION_STOPPED");
        }

        synchronized void noteMigrationFailure(C05Failure failure) {
            if (firstMigrationFailure == null) firstMigrationFailure = failure;
        }

        synchronized C05Failure firstMigrationFailure() { return firstMigrationFailure; }
        synchronized void retireMigration() { retiring = true; }
        synchronized boolean retiring() { return retiring; }
        void beginMigrationJdbc() throws SQLException {
            try (var permit = admit()) {
                permit.delegateMigration();
            }
        }
        private synchronized void stop(String failure) {
            if (reason == null) reason = failure;
        }
        synchronized boolean stopped() { return reason != null; }
        synchronized SQLException rejection() {
            if (retiring && reason == null) return new Retired();
            return new SQLException(reason == null ? "C05_MIGRATION_CLOSING" : reason);
        }
        synchronized void requireRunning() throws SQLException {
            if (reason != null || retiring) throw rejection();
        }

        // Admission and stopping are ordered by this monitor. No JDBC work runs under it.
        Permit admit() throws SQLException { return admit(Admission.OTHER); }

        Permit admit(Admission operation) throws SQLException {
            Permit permit = reserve();
            if (onAdmission != null) {
                try {
                    onAdmission.accept(operation);
                } catch (RuntimeException | Error failure) {
                    permit.close();
                    throw failure;
                }
            }
            return permit;
        }

        private synchronized Permit reserve() throws SQLException {
            requireRunning();
            pending++;
            return new Permit();
        }

        synchronized int pending() { return pending; }

        final class Permit implements AutoCloseable {
            enum State { ADMITTED, DELEGATED, COMPLETED }
            private State state = State.ADMITTED;

            void delegate() {
                synchronized (Stop.this) {
                    if (state != State.ADMITTED) throw new IllegalStateException("DATABASE_INVALID_PERMIT");
                    state = State.DELEGATED;
                }
            }

            void delegateMigration() throws SQLException {
                synchronized (Stop.this) {
                    requireRunning();
                    delegate();
                }
            }

            @Override public void close() {
                synchronized (Stop.this) {
                    if (state != State.COMPLETED) {
                        state = State.COMPLETED;
                        pending--;
                    }
                }
            }
        }
    }

    ValidatingDataSource(Open open, DatabaseSessionValidator.Expected expected,
            Consumer<Connection> evict, Runnable shutdown, boolean protectLoan) {
        this(open, expected, evict, shutdown, protectLoan, null);
    }

    ValidatingDataSource(Open open, DatabaseSessionValidator.Expected expected,
            Consumer<Connection> evict, Runnable shutdown, boolean protectLoan,
            ApprovedJdbcOperations operations) {
        this(open, expected, evict, shutdown, protectLoan, operations, new Stop());
    }

    ValidatingDataSource(Open open, DatabaseSessionValidator.Expected expected,
            Consumer<Connection> evict, Runnable shutdown, boolean protectLoan,
            ApprovedJdbcOperations operations, Stop stop) {
        this(open, expected, evict, shutdown, protectLoan, operations, stop, false);
    }

    ValidatingDataSource(Open open, DatabaseSessionValidator.Expected expected,
            Consumer<Connection> evict, Runnable shutdown, boolean protectLoan,
            ApprovedJdbcOperations operations, Stop stop, boolean c05Migration) {
        this.open = open;
        this.expected = expected;
        this.evict = evict;
        this.shutdown = shutdown;
        this.protectLoan = protectLoan;
        this.operations = operations;
        this.stop = stop;
        this.c05Migration = c05Migration;
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        // Hikari also uses this value to wait for its add-connection executor during shutdown.
        return c05Migration && !protectLoan ? DatabaseConnectionFactory.CONNECT_TIMEOUT_SECONDS
                : super.getLoginTimeout();
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        // The driver property is already fixed. Acknowledge only that same timeout.
        if (c05Migration && !protectLoan && seconds == DatabaseConnectionFactory.CONNECT_TIMEOUT_SECONDS) return;
        super.setLoginTimeout(seconds);
    }

    @Override
    public Connection getConnection() throws SQLException {
        Connection connection = acquire();
        if (operations != null) {
            return new Loan(connection).business();
        }
        if (c05Migration && protectLoan) {
            var loan = new MigrationLoan(connection);
            try {
                synchronized (stop) {
                    stop.requireRunning();
                    if (closed.get()) throw new SQLException("C05_MIGRATION_SOURCE_CLOSED");
                    migrationLoans.add(loan);
                }
            } catch (SQLException failure) {
                release(connection);
                throw failure;
            }
            return migrationGuard(Connection.class, connection, loan, null);
        }
        return protectLoan ? guarded(Connection.class, connection) : connection;
    }

    private Connection acquire() throws SQLException {
        if (closed.get()) {
            throw new SQLException("DATABASE_SOURCE_CLOSED");
        }
        stop.requireRunning();
        Connection connection = null;
        boolean opening = true;
        try {
            connection = open.get();
            opening = false;
            stop.requireRunning();
            try (var inspection = stop.admit()) {
                var validator = new DatabaseSessionValidator();
                if (c05Migration) {
                    inspection.delegateMigration();
                    validator.validateMigrationLoan(connection, expected, true, stop::beginMigrationJdbc);
                } else {
                    inspection.delegate();
                    validator.validate(connection, expected);
                }
            }
            if (closed.get()) {
                throw new SQLException("DATABASE_SOURCE_CLOSED");
            }
            // Admission here is the logical handoff. A later stop invalidates the returned guard.
            try (var handoff = stop.admit(Stop.Admission.HANDOFF)) {
                if (c05Migration) handoff.delegateMigration();
                else stop.requireRunning();
                return connection;
            }
        } catch (SQLException | RuntimeException failure) {
            if (c05Migration && !Stop.isRetirementCancellation(failure)) {
                var phase = protectLoan ? C05Phase.LOAN : C05Phase.PHYSICAL_INITIALIZE;
                if (failure instanceof DatabaseSessionValidator.Rejected) {
                    stop.migrationFailure(phase, C05Jdbc.GET_CONNECTION, C05Sql.SESSION_CHECK, failure);
                } else {
                    var kind = protectLoan && opening ? C05Kind.LIBRARY_INTERNAL : C05Kind.CONTROL;
                    stop.migrationFailed(phase, kind, C05Jdbc.GET_CONNECTION, C05Sql.NONE,
                            C05Reason.SOURCE_REJECTED);
                }
            }
            if (connection != null) {
                release(connection);
            }
            stop.requireRunning();
            throw new SQLException("DATABASE_CONNECTION_REJECTED");
        }
    }

    void requireMigrationHealthy() {
        if (!c05Migration || closed.get() || stop.stopped() || !migrationLoans.isEmpty()) {
            if (c05Migration) stop.migrationFailed();
            throw new IllegalStateException("C05_MIGRATION_STOPPED");
        }
    }

    void stopMigration() {
        if (c05Migration) stop.migrationFailed(C05Phase.ENTRY, C05Kind.CONTROL, C05Jdbc.OTHER,
                C05Sql.NONE, C05Reason.CALLBACK_FAILED);
    }

    void stopAfterLibraryFailure() {
        if (c05Migration) stop.migrationFailed(C05Phase.FLYWAY, C05Kind.LIBRARY_INTERNAL, C05Jdbc.OTHER,
                C05Sql.NONE, C05Reason.CALLBACK_FAILED);
    }

    void rejectInitialLoan() {
        stop.migrationFailed(C05Phase.LOAN, C05Kind.CONTROL, C05Jdbc.IS_CLOSED, C05Sql.NONE, C05Reason.SOURCE_REJECTED);
    }

    C05Failure firstMigrationFailure() { return stop.firstMigrationFailure(); }

    boolean migrationCleanupFailed() { return stop.releaseFailure(); }

    /** Boundary presented only to Hikari. The raw driver connection remains tracked by the factory. */
    static Connection migrationPhysicalGuard(Connection connection, Stop stop) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (method.getDeclaringClass() == Object.class) {
                        return switch (name) {
                            case "equals" -> proxy == args[0];
                            case "hashCode" -> System.identityHashCode(proxy);
                            default -> "C05PhysicalConnection";
                        };
                    }
                    if (!Set.of("close", "abort", "rollback", "isClosed").contains(name)) stop.beginMigrationJdbc();
                    try {
                        return method.invoke(connection, args);
                    } catch (InvocationTargetException failure) {
                        var jdbc = c05Jdbc(name);
                        boolean closing = "close".equals(name) || "abort".equals(name) || "isClosed".equals(name);
                        var phase = stop.retiring() ? C05Phase.SHUTDOWN
                                : closing ? C05Phase.RETURN : C05Phase.PHYSICAL_JDBC;
                        stop.migrationFailure(phase,
                                jdbc, C05Sql.NONE, failure.getCause());
                        if (closing) {
                            stop.releaseFailed();
                        }
                        throw new SQLException("C05_MIGRATION_PHYSICAL_JDBC");
                    }
                });
    }

    <T> T inTransaction(java.util.function.Function<Connection, T> work) throws SQLException {
        return inTransaction(TransactionDefinition.TIMEOUT_DEFAULT, work);
    }

    <T> T inTransaction(int timeout, java.util.function.Function<Connection, T> work) throws SQLException {
        if (operations == null) {
            throw ApprovedJdbcOperations.rejected();
        }
        Loan loan;
        try {
            loan = new Loan(acquire());
        } catch (SQLException failure) {
            throw new TransactionNotStarted(stop.stopped());
        }
        Throwable failure = null;
        T result = null;
        try {
            var control = loan.control();
            var source = new AbstractDataSource() {
                @Override public Connection getConnection() { return control; }
                @Override public Connection getConnection(String username, String password) throws SQLException {
                    throw ApprovedJdbcOperations.rejected();
                }
            };
            loan.transactionSource = source;
            loan.transactionControl = control;
            var manager = new DataSourceTransactionManager(source);
            manager.setRollbackOnCommitFailure(false);
            var template = new TransactionTemplate(manager);
            template.setTimeout(timeout);
            result = template.execute(status -> work.apply(loan.business()));
        } catch (RuntimeException | Error transactionFailure) {
            if (transactionFailure instanceof Error error && loan.outcome != Outcome.COMMITTED) throw error;
            failure = transactionFailure;
            if (loan.outcome == Outcome.COMMITTED) loan.failed = true;
        } finally {
            try {
                loan.close();
            } catch (SQLException cleanupFailure) {
                loan.issues.add(Infrastructure.RETURN_FAILED);
            }
        }
        if (stop.stopped()) loan.issues.add(Infrastructure.STOPPED);
        if (failure != null && (loan.outcome != Outcome.ROLLED_BACK || !loan.issues.isEmpty())) {
            if (loan.outcome == Outcome.COMMITTED) loan.issues.add(Infrastructure.SPRING_COMPLETION_FAILED);
            throw new TransactionFailure(loan.outcome, loan.issues);
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            runtimeFailure.addSuppressed(new TransactionFailure(loan.outcome, loan.issues));
            throw runtimeFailure;
        }
        if (loan.outcome != Outcome.COMMITTED || !loan.issues.isEmpty()) {
            throw new TransactionFailure(loan.outcome, loan.issues);
        }
        return result;
    }

    enum Outcome { NOT_STARTED, ACTIVE, ROLLED_BACK, COMMITTED, UNKNOWN }
    enum Infrastructure { STOPPED, DISCARDED, END_UNCONFIRMED, RETURN_FAILED, RESTORE_FAILED, SPRING_COMPLETION_FAILED }

    static final class TransactionNotStarted extends SQLException {
        private final boolean stopped;

        TransactionNotStarted(boolean stopped) {
            super("DATABASE_TRANSACTION_NOT_STARTED");
            this.stopped = stopped;
        }

        Outcome outcome() { return Outcome.NOT_STARTED; }
        boolean stopped() { return stopped; }
    }

    static final class TransactionFailure extends IllegalStateException {
        private final Outcome outcome;
        private final java.util.Set<Infrastructure> infrastructure;

        TransactionFailure(Outcome outcome, java.util.Set<Infrastructure> infrastructure) {
            super("DATABASE_TRANSACTION_" + outcome);
            this.outcome = outcome;
            this.infrastructure = java.util.Set.copyOf(infrastructure);
        }

        Outcome outcome() { return outcome; }
        java.util.Set<Infrastructure> infrastructure() { return infrastructure; }
    }

    static Object objectMethod(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "toString" -> "Restricted JDBC handle";
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> throw new IllegalStateException("DATABASE_JDBC_OPERATION_REJECTED");
        };
    }

    final class Loan implements AutoCloseable {
        private final Connection connection;
        private final Connection business;
        private boolean returned;
        private boolean failed;
        private boolean active;
        private Outcome outcome = Outcome.NOT_STARTED;
        private final java.util.EnumSet<Infrastructure> issues = java.util.EnumSet.noneOf(Infrastructure.class);
        private DataSource transactionSource;
        private Connection transactionControl;

        Loan(Connection connection) {
            this.connection = connection;
            business = proxy(Connection.class, this::businessCall);
        }

        private <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
        }

        Connection business() { return business; }
        boolean returned() { return returned; }

        void requireOpen() throws SQLException {
            requireUsable();
            stop.requireRunning();
        }

        Stop.Permit admit() throws SQLException {
            requireOpen();
            return stop.admit();
        }

        void requireUsable() throws SQLException {
            if (returned || failed || closed.get()) throw new SQLException("DATABASE_LOAN_INACTIVE");
        }

        int executionTimeout(int statementTimeout) throws SQLException {
            requireUsable();
            if (transactionSource == null) return statementTimeout;
            try {
                Object resource = TransactionSynchronizationManager.getResource(transactionSource);
                if (!active || !(resource instanceof ConnectionHolder holder)
                        || holder.getConnection() != transactionControl) {
                    throw new SQLException("DATABASE_TRANSACTION_RESOURCE_REJECTED");
                }
                if (!holder.hasTimeout()) return statementTimeout;
                return ApprovedJdbcOperations.limitTimeout(statementTimeout, holder.getTimeToLiveInMillis());
            } catch (RuntimeException failure) {
                throw new SQLException("DATABASE_TRANSACTION_DEADLINE_REJECTED");
            }
        }

        SQLException failed() {
            failed = true;
            return new SQLException("DATABASE_JDBC_FAILED");
        }

        private synchronized Object businessCall(Object proxy, Method method, Object[] args) throws Throwable {
            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
            if ("isClosed".equals(method.getName())) return returned || failed;
            if ("close".equals(method.getName())) {
                if (active) throw ApprovedJdbcOperations.rejected();
                close();
                return null;
            }
            requireOpen();
            return switch (method.getName()) {
                case "isWrapperFor" -> false;
                case "getAutoCommit" -> call(connection, method, args);
                case "prepareStatement" -> {
                    if (method.getParameterCount() != 1) throw ApprovedJdbcOperations.rejected();
                    try (var prepare = admit()) {
                        prepare.delegate();
                        yield operations.prepare(connection, (String) args[0], this);
                    } catch (SQLFeatureNotSupportedException rejection) {
                        throw rejection;
                    } catch (SQLException | RuntimeException failure) {
                        throw failed();
                    }
                }
                case "setClientInfo" -> throw new java.sql.SQLClientInfoException();
                default -> throw ApprovedJdbcOperations.rejected();
            };
        }

        Connection control() {
            return proxy(Connection.class, this::controlCall);
        }

        private synchronized Object controlCall(Object proxy, Method method, Object[] args) throws SQLException {
            if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
            String name = method.getName();
            if ("close".equals(name)) return null;
            if ("rollback".equals(name) && active && !returned && outcome == Outcome.ACTIVE) {
                rollback();
                return null;
            }
            if ("commit".equals(name)) {
                if (!active || outcome != Outcome.ACTIVE || returned) throw ApprovedJdbcOperations.rejected();
                Stop.Permit permit;
                try {
                    permit = admit();
                } catch (SQLException denied) {
                    rollback();
                    throw denied;
                }
                try (permit) {
                    permit.delegate();
                    try {
                        connection.commit();
                        outcome = Outcome.COMMITTED;
                        active = false;
                    } catch (SQLException | RuntimeException failure) {
                        failed = true;
                        outcome = Outcome.UNKNOWN;
                        throw new SQLException("DATABASE_COMMIT_OUTCOME_UNKNOWN");
                    }
                }
                return null;
            }
            if ("setAutoCommit".equals(name) && (boolean) args[0]) {
                if (active || failed || returned || stop.stopped()) throw ApprovedJdbcOperations.rejected();
                try {
                    return call(connection, method, args);
                } catch (SQLException failure) {
                    issues.add(Infrastructure.RESTORE_FAILED);
                    throw failure;
                }
            }
            requireOpen();
            return switch (name) {
                case "getAutoCommit" -> call(connection, method, args);
                case "setAutoCommit" -> {
                    if (active) throw ApprovedJdbcOperations.rejected();
                    try (var start = admit()) {
                        start.delegate();
                        try {
                            call(connection, method, args);
                            active = true;
                            outcome = Outcome.ACTIVE;
                        } catch (SQLException failure) {
                            outcome = Outcome.UNKNOWN;
                            throw failure;
                        }
                    }
                    yield null;
                }
                default -> throw ApprovedJdbcOperations.rejected();
            };
        }

        private void rollback() throws SQLException {
            try {
                connection.rollback();
                outcome = Outcome.ROLLED_BACK;
                active = false;
            } catch (SQLException | RuntimeException failure) {
                outcome = Outcome.UNKNOWN;
                throw failed();
            }
        }

        ResultSet rows(ResultSet rows) {
            return proxy(ResultSet.class, (proxy, method, args) -> {
                synchronized (this) {
                    if (method.getDeclaringClass() == Object.class) return objectMethod(proxy, method, args);
                    if ("close".equals(method.getName())) {
                        return returned ? null : call(rows, method, args);
                    }
                    requireOpen();
                    return switch (method.getName()) {
                        case "isWrapperFor" -> false;
                        case "next", "isClosed", "wasNull", "getString", "getInt", "getLong",
                                "getBoolean", "getBytes", "findColumn" -> call(rows, method, args);
                        default -> throw ApprovedJdbcOperations.rejected();
                    };
                }
            });
        }

        private Object call(Object target, Method method, Object[] args) throws SQLException {
            try {
                return method.invoke(target, args);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw failed();
            }
        }

        @Override
        public synchronized void close() throws SQLException {
            if (returned) return;
            returned = true;
            if (active && !failed && stop.stopped()) {
                try {
                    rollback();
                } catch (SQLException | RuntimeException failure) {
                    failed = true;
                    var rollback = new SQLException("DATABASE_STOP_ROLLBACK_FAILED");
                    try {
                        discard();
                    } catch (SQLException discardFailure) {
                        rollback.addSuppressed(discardFailure);
                    }
                    throw rollback;
                }
            }
            if (active || failed || stop.stopped()) {
                if (outcome == Outcome.ACTIVE) outcome = Outcome.UNKNOWN;
                discard();
                throw new SQLException("DATABASE_CONNECTION_DISCARDED");
            }
            try {
                try (var inspection = stop.admit()) {
                    inspection.delegate();
                    new DatabaseSessionValidator().validate(connection, expected);
                }
                stop.requireRunning();
                connection.close();
            } catch (SQLException | RuntimeException failure) {
                discard();
                throw new SQLException("DATABASE_CONNECTION_RETURN_FAILED");
            }
        }

        private void discard() throws SQLException {
            issues.add(Infrastructure.DISCARDED);
            try {
                release(connection);
            } catch (SQLException failure) {
                issues.add(Infrastructure.END_UNCONFIRMED);
                throw failure;
            }
        }
    }

    private static final String C05_SCHEMA = "jobridge_attendance_test";
    private static final String FLYWAY_WSREP_CHECK = "SELECT @@GLOBAL.WSREP_ON";
    private static final String C05_WSREP_LOOKUP = """
            SELECT CASE
                WHEN COUNT(*) = 0 THEN 0
                WHEN COUNT(*) = 1 AND MIN(CAST(VARIABLE_VALUE AS BINARY)) = 'OFF' THEN 1
                WHEN COUNT(*) = 1 AND MIN(CAST(VARIABLE_VALUE AS BINARY)) = 'ON' THEN 2
                ELSE 3
            END
            FROM information_schema.GLOBAL_VARIABLES
            WHERE VARIABLE_NAME = 'WSREP_ON'
            """;
    private static final String ACQUIRE_LOCK = "SELECT GET_LOCK(?,10)";
    private static final String LOCK_NAME = "Flyway-(?:0|-?[1-9][0-9]{0,9})";
    private static final Pattern RELEASE_LOCK = Pattern.compile("SELECT RELEASE_LOCK\\('(" + LOCK_NAME + ")'\\)");
    private static final Pattern NAMED_LOCK = Pattern.compile(LOCK_NAME);

    private enum MigrationState { AUTOCOMMIT, TRANSACTION, ENDED }

    private static C05Jdbc c05Jdbc(String name) {
        return switch (name) {
            case "getMetaData", "getTables" -> C05Jdbc.METADATA;
            case "isValid" -> C05Jdbc.IS_VALID;
            case "close", "free" -> C05Jdbc.CLOSE;
            case "abort" -> C05Jdbc.ABORT;
            case "isClosed" -> C05Jdbc.IS_CLOSED;
            case "createStatement" -> C05Jdbc.CREATE_STATEMENT;
            case "prepareStatement", "prepareCall" -> C05Jdbc.PREPARE_STATEMENT;
            case "execute" -> C05Jdbc.EXECUTE;
            case "executeQuery" -> C05Jdbc.EXECUTE_QUERY;
            case "executeUpdate", "executeLargeUpdate" -> C05Jdbc.EXECUTE_UPDATE;
            case "executeBatch", "executeLargeBatch" -> C05Jdbc.EXECUTE_BATCH;
            case "getResultSet" -> C05Jdbc.GET_RESULT_SET;
            case "getMoreResults" -> C05Jdbc.GET_MORE_RESULTS;
            case "getUpdateCount", "getLargeUpdateCount" -> C05Jdbc.GET_UPDATE_COUNT;
            case "getWarnings" -> C05Jdbc.GET_WARNINGS;
            case "next" -> C05Jdbc.RESULT_NEXT;
            case "getInt", "getLong", "getObject", "getString", "getBoolean", "getTimestamp", "wasNull" ->
                    C05Jdbc.RESULT_READ;
            case "setString", "setInt", "setLong", "setBoolean", "setObject", "setNull", "clearParameters" -> C05Jdbc.BIND;
            case "getAutoCommit", "setAutoCommit" -> C05Jdbc.AUTOCOMMIT;
            case "commit" -> C05Jdbc.COMMIT;
            case "rollback" -> C05Jdbc.ROLLBACK;
            case "setCatalog" -> C05Jdbc.SET_CATALOG;
            case "setQueryTimeout" -> C05Jdbc.SET_QUERY_TIMEOUT;
            case "getTransactionIsolation", "getNetworkTimeout", "isReadOnly" -> C05Jdbc.SESSION_STATE;
            case "setSchema", "setTransactionIsolation", "setNetworkTimeout", "unwrap" -> C05Jdbc.SESSION_CHANGE;
            default -> C05Jdbc.OTHER;
        };
    }

    private static final Pattern C05_SQL_PREFIX = Pattern.compile("\\A(?:\\s*--[^\\r\\n]*\\R)*\\s*");

    private static C05Sql c05Sql(String text) {
        if (text == null) return C05Sql.NONE;
        if (ACQUIRE_LOCK.equals(text)) return C05Sql.NAMED_LOCK_ACQUIRE;
        if (RELEASE_LOCK.matcher(text).matches()) return C05Sql.NAMED_LOCK_RELEASE;
        String sql = C05_SQL_PREFIX.matcher(text).replaceFirst("").toUpperCase(java.util.Locale.ROOT);
        if (sql.contains("FLYWAY_SCHEMA_HISTORY")) {
            if (sql.startsWith("CREATE INDEX ") || sql.startsWith("CREATE UNIQUE INDEX ")) return C05Sql.HISTORY_INDEX;
            if (sql.startsWith("CREATE ")) return C05Sql.HISTORY_CREATE;
            if (sql.startsWith("INSERT ")) return C05Sql.HISTORY_WRITE;
            if (sql.startsWith("SELECT ")) {
                return sql.endsWith("FOR UPDATE") ? C05Sql.HISTORY_LOCK : C05Sql.HISTORY_READ;
            }
        }
        if (sql.contains("INFORMATION_SCHEMA.")) return C05Sql.SCHEMA_METADATA;
        if (sql.startsWith("CREATE ") || sql.startsWith("ALTER ") || sql.startsWith("DROP ")) return C05Sql.DDL;
        if (sql.startsWith("SET ") || sql.startsWith("SELECT @@") || sql.startsWith("SELECT DATABASE()")
                || sql.startsWith("SELECT VERSION()")) return C05Sql.SESSION_CHECK;
        return C05Sql.OTHER;
    }

    // This context contains only a classification, including when a later JDBC accessor fails.
    private static final class C05Statement {
        private C05Sql sql;

        C05Statement(C05Sql sql) { this.sql = sql; }
    }

    private final class MigrationLoan {
        private final Connection connection;
        private MigrationState state = MigrationState.AUTOCOMMIT;
        private boolean returned;
        private final Map<String, Integer> locks = new HashMap<>();
        private int unreadLocks;

        MigrationLoan(Connection connection) { this.connection = connection; }

        void check() throws SQLException {
            if (state == MigrationState.ENDED) throw new MigrationRejected(C05Reason.TRANSACTION_ENDED);
            new DatabaseSessionValidator().validateMigrationLoan(connection, expected,
                    state == MigrationState.AUTOCOMMIT, stop::beginMigrationJdbc);
        }

        void changeAutoCommit(boolean desired) throws SQLException {
            boolean current = state == MigrationState.AUTOCOMMIT;
            if (desired == current) {
                check();
                return;
            }
            // Only an explicit commit/rollback can authorize the transition back to auto-commit.
            if (desired && state != MigrationState.ENDED) throw new MigrationRejected(C05Reason.TRANSACTION_UNRESOLVED);
            if (!desired) check();
            else {
                stop.beginMigrationJdbc();
                if (connection.getAutoCommit()) throw new MigrationRejected(C05Reason.TRANSACTION_STATE);
            }
            try (var mutation = stop.admit()) {
                mutation.delegateMigration();
                connection.setAutoCommit(desired);
            }
            state = desired ? MigrationState.AUTOCOMMIT : MigrationState.TRANSACTION;
            check();
        }

        void finishTransaction(boolean commit) throws SQLException {
            if (state != MigrationState.TRANSACTION) throw new MigrationRejected(C05Reason.TRANSACTION_STATE);
            if (commit) {
                check();
                try (var mutation = stop.admit()) {
                    mutation.delegateMigration();
                    connection.commit();
                }
            } else {
                connection.rollback();
            }
            state = MigrationState.ENDED;
        }

        void closeLoan() throws SQLException {
            if (returned) return;
            returned = true;
            try {
                if (stop.stopped()) {
                    release(connection);
                    return;
                }
                try {
                    if (state != MigrationState.AUTOCOMMIT || !locks.isEmpty() || unreadLocks != 0) {
                        throw new MigrationRejected(C05Reason.RETURN_STATE);
                    }
                    check();
                    stop.beginMigrationJdbc();
                    connection.close();
                    if (!connection.isClosed()) throw new MigrationRejected(C05Reason.RETURN_OPEN);
                    if (stop.stopped()) throw stop.rejection();
                } catch (SQLException | RuntimeException failure) {
                    stop.migrationFailure(C05Phase.RETURN, C05Jdbc.CLOSE, C05Sql.NONE, failure);
                    release(connection);
                    throw new SQLException("C05_MIGRATION_RETURN_FAILED");
                }
            } finally {
                migrationLoans.remove(this);
            }
        }
    }

    private static void requireLockResult(ResultSet row) throws SQLException {
        if (row == null || row.getInt(1) != 1 || row.wasNull()) {
            throw new MigrationRejected(C05Reason.LOCK_RESULT);
        }
    }

    private static final class NamedLock {
        final boolean acquisition;
        String target;
        LockResult result;

        NamedLock(boolean acquisition, String target) {
            this.acquisition = acquisition;
            this.target = target;
        }

    }

    private static final class LockResult {
        boolean onRow;
        boolean confirmed;
    }

    private static NamedLock namedLock(String sql) {
        if (ACQUIRE_LOCK.equals(sql)) return new NamedLock(true, null);
        if (sql == null) return null;
        var match = RELEASE_LOCK.matcher(sql);
        return match.matches() ? new NamedLock(false, match.group(1)) : null;
    }

    private static boolean validLockName(Object value) {
        if (!(value instanceof String name) || !NAMED_LOCK.matcher(name).matches()) return false;
        try {
            Integer.parseInt(name.substring("Flyway-".length()));
            return true;
        } catch (NumberFormatException failure) {
            return false;
        }
    }

    private boolean readWsrepResult(ResultSet rows, Object column) throws SQLException {
        if (!Integer.valueOf(1).equals(column)) throw new MigrationRejected(C05Reason.WSREP_RESULT);
        // Flyway has already advanced to the single aggregate row.
        int state = rows.getInt(1);
        stop.beginMigrationJdbc();
        if (rows.wasNull()) throw new MigrationRejected(C05Reason.WSREP_RESULT);
        stop.beginMigrationJdbc();
        if (rows.next()) throw new MigrationRejected(C05Reason.WSREP_RESULT);
        return switch (state) {
            case 0, 1 -> false; // Confirmed absent and explicitly OFF, respectively.
            case 2 -> throw new MigrationRejected(C05Reason.WSREP_ON);
            default -> throw new MigrationRejected(C05Reason.WSREP_VALUE);
        };
    }

    private <T> T migrationGuard(Class<T> type, T jdbc, MigrationLoan loan, NamedLock lock) {
        return migrationGuard(type, jdbc, loan, lock, null, new C05Statement(C05Sql.NONE));
    }

    private <T> T migrationGuard(Class<T> type, T jdbc, MigrationLoan loan, NamedLock lock, LockResult lockResult,
            C05Statement context) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            String name = method.getName();
            if (method.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> type.getSimpleName();
                };
            }
            synchronized (loan) {
                boolean connection = jdbc instanceof Connection;
                var operation = c05Jdbc(name);
                var sql = context.sql;
                if (jdbc instanceof DatabaseMetaData && "getTables".equals(name)) sql = C05Sql.SCHEMA_METADATA;
                if (operation == C05Jdbc.PREPARE_STATEMENT || operation == C05Jdbc.EXECUTE
                        || operation == C05Jdbc.EXECUTE_QUERY || operation == C05Jdbc.EXECUTE_UPDATE) {
                    if (args != null && args.length > 0 && args[0] instanceof String text) {
                        sql = c05Sql(text);
                        if (jdbc instanceof Statement) context.sql = sql;
                    }
                }
                boolean wsrepLookup = connection && "prepareStatement".equals(name) && args.length == 1
                        && FLYWAY_WSREP_CHECK.equals(args[0]);
                if (wsrepLookup) sql = C05Sql.WSREP_CHECK;
                if ("close".equals(name) && connection) {
                    loan.closeLoan();
                    return null;
                }
                if ("isClosed".equals(name) && connection) {
                    try {
                        return loan.returned || loan.connection.isClosed();
                    } catch (SQLException | RuntimeException failure) {
                        stop.migrationFailure(C05Phase.LOAN_JDBC, operation, sql, failure);
                        throw new SQLException("C05_MIGRATION_LOAN_STATE");
                    }
                }
                if ("isWrapperFor".equals(name)) return false;
                boolean cleanup = "close".equals(name) || "free".equals(name)
                        || (connection && "rollback".equals(name) && method.getParameterCount() == 0);
                if (!cleanup && (loan.returned || closed.get())) {
                    var reason = loan.returned ? C05Reason.LOAN_CLOSED : C05Reason.SOURCE_CLOSED;
                    stop.noteMigrationFailure(new C05Failure(C05Phase.LOAN_JDBC, C05Kind.CONTROL,
                            operation, sql, reason, null, null));
                    throw new MigrationRejected(reason);
                }
                try (var permit = cleanup ? null : stop.admit()) {
                    if (permit != null) {
                        if (loan.state == MigrationState.ENDED && !(connection
                                && ("getAutoCommit".equals(name)
                                    || ("setAutoCommit".equals(name) && Boolean.TRUE.equals(args[0]))))) {
                            throw new MigrationRejected(C05Reason.TRANSACTION_ENDED);
                        }
                        permit.delegateMigration();
                    }
                    switch (name) {
                        case "setCatalog":
                            if (!(C05_SCHEMA.equals(expected.schema())
                                    || "jobridge_attendance_cd_it".equals(expected.schema()))
                                    || !expected.schema().equals(args[0])) {
                                throw new MigrationRejected(C05Reason.CATALOG);
                            }
                            loan.check();
                            return null;
                        case "setAutoCommit":
                            loan.changeAutoCommit((boolean) args[0]);
                            return null;
                        case "getAutoCommit":
                            boolean actual = loan.connection.getAutoCommit();
                            if (actual != (loan.state == MigrationState.AUTOCOMMIT)) {
                                throw new MigrationRejected(C05Reason.TRANSACTION_STATE);
                            }
                            return actual;
                        case "commit":
                            loan.finishTransaction(true);
                            return null;
                        case "rollback":
                            if (method.getParameterCount() != 0 || loan.returned) {
                                throw new MigrationRejected(C05Reason.ROLLBACK);
                            }
                            loan.finishTransaction(false);
                            return null;
                        case "unwrap", "abort", "setSchema", "setTransactionIsolation", "setNetworkTimeout":
                            throw new MigrationRejected(C05Reason.SESSION_CHANGE);
                        case "setQueryTimeout":
                            if ((int) args[0] <= 0 || (int) args[0] > 5) {
                                throw new MigrationRejected(C05Reason.QUERY_TIMEOUT);
                            }
                            break;
                        default:
                            break;
                    }
                    if (lock != null && jdbc instanceof PreparedStatement) {
                        if (name.startsWith("execute") && (method.getParameterCount() != 0
                                || !name.equals(lock.acquisition ? "executeQuery" : "execute")
                                || !validLockName(lock.target) || lock.result != null
                                || (!lock.acquisition && !loan.locks.containsKey(lock.target)))) {
                            throw new MigrationRejected(C05Reason.LOCK_CALL);
                        }
                        if (lock.acquisition && "setString".equals(name)
                                && (!Integer.valueOf(1).equals(args[0]) || !validLockName(args[1]) || lock.result != null)) {
                            throw new MigrationRejected(C05Reason.LOCK_PARAMETER);
                        }
                        if ("clearParameters".equals(name)) {
                            if (lock.result != null) throw new MigrationRejected(C05Reason.LOCK_PARAMETER);
                            if (lock.acquisition) lock.target = null;
                        }
                        if (name.startsWith("set") && method.getDeclaringClass() == PreparedStatement.class
                                && !(lock.acquisition && "setString".equals(name))) {
                            throw new MigrationRejected(C05Reason.LOCK_PARAMETER);
                        }
                    }
                    if (lock != null && lock.acquisition && "close".equals(name) && lock.result != null
                            && (jdbc instanceof PreparedStatement || lock.result == lockResult)) {
                        if (!lock.result.confirmed) stop.migrationFailed(C05Phase.LOAN_JDBC, C05Kind.CONTROL,
                                operation, sql, C05Reason.LOCK_RESULT);
                        lock.result = null;
                        loan.unreadLocks--;
                    }
                    if (lockResult != null && !"close".equals(name) && lock.result != lockResult) {
                        throw new MigrationRejected(C05Reason.LOCK_RESULT_CLOSED);
                    }
                    if (sql == C05Sql.WSREP_CHECK && jdbc instanceof ResultSet rows && "getBoolean".equals(name)) {
                        return readWsrepResult(rows, args[0]);
                    }
                    Object result = method.invoke(jdbc, wsrepLookup ? new Object[]{C05_WSREP_LOOKUP} : args);
                    if (sql == C05Sql.WSREP_CHECK && jdbc instanceof ResultSet && "next".equals(name)
                            && !Boolean.TRUE.equals(result)) {
                        throw new MigrationRejected(C05Reason.WSREP_RESULT);
                    }
                    if (connection && result instanceof Statement statement) {
                        try {
                            stop.beginMigrationJdbc();
                            statement.setQueryTimeout(5);
                        } catch (SQLException | RuntimeException failure) {
                            stop.migrationFailure(C05Phase.LOAN_JDBC, C05Jdbc.SET_QUERY_TIMEOUT, sql, failure);
                            try {
                                statement.close();
                            } catch (SQLException | RuntimeException closeFailure) {
                                stop.releaseFailed();
                            }
                            throw failure;
                        }
                        String statementSql = "prepareStatement".equals(name) ? (String) args[0] : null;
                        if (statement instanceof CallableStatement) {
                            stop.noteMigrationFailure(new C05Failure(C05Phase.LOAN_JDBC, C05Kind.CONTROL,
                                    operation, sql, C05Reason.CALLABLE, null, null));
                            try {
                                statement.close();
                            } catch (SQLException | RuntimeException failure) {
                                stop.releaseFailed();
                            }
                            throw new MigrationRejected(C05Reason.CALLABLE);
                        }
                        if (statement instanceof PreparedStatement prepared) {
                            return migrationGuard(PreparedStatement.class, prepared, loan, namedLock(statementSql), null,
                                    new C05Statement(sql));
                        }
                        return migrationGuard(Statement.class, statement, loan, null);
                    }
                    if (lock != null && lock.acquisition) {
                        if (jdbc instanceof PreparedStatement && "setString".equals(name)) lock.target = (String) args[1];
                        if (jdbc instanceof PreparedStatement && "executeQuery".equals(name)) {
                            if (!(result instanceof ResultSet)) throw new MigrationRejected(C05Reason.LOCK_RESULT);
                            lock.result = new LockResult();
                            loan.unreadLocks++;
                        }
                        if (jdbc instanceof ResultSet && "next".equals(name)) {
                            if (lockResult == null || lockResult.onRow || !Boolean.TRUE.equals(result)) {
                                throw new MigrationRejected(C05Reason.LOCK_RESULT);
                            }
                            lockResult.onRow = true;
                        }
                        if (jdbc instanceof ResultSet row && "getInt".equals(name)) {
                            stop.beginMigrationJdbc();
                            if (lockResult == null || !lockResult.onRow || !Integer.valueOf(1).equals(args[0])
                                    || !Integer.valueOf(1).equals(result) || row.wasNull()) {
                                throw new MigrationRejected(C05Reason.LOCK_RESULT);
                            }
                            if (!lockResult.confirmed) {
                                loan.locks.merge(lock.target, 1, Integer::sum);
                                lockResult.confirmed = true;
                            }
                        }
                    }
                    if (lock != null && !lock.acquisition && "execute".equals(name)) {
                        if (!Boolean.TRUE.equals(result)) {
                            throw new MigrationRejected(C05Reason.LOCK_RESULT);
                        }
                        stop.beginMigrationJdbc();
                        try (ResultSet row = ((PreparedStatement) jdbc).getResultSet()) {
                            stop.beginMigrationJdbc();
                            if (row == null || !row.next()) throw new MigrationRejected(C05Reason.LOCK_RESULT);
                            stop.beginMigrationJdbc();
                            requireLockResult(row);
                            stop.beginMigrationJdbc();
                            if (row.next()) throw new MigrationRejected(C05Reason.LOCK_RESULT);
                        }
                        loan.locks.computeIfPresent(lock.target, (key, count) -> count == 1 ? null : count - 1);
                    }
                    return switch (result) {
                        case Connection ignored -> migrationGuard(Connection.class, loan.connection, loan, null);
                        case ResultSet value -> migrationGuard(ResultSet.class, value, loan, lock,
                                lock == null ? null : lock.result, new C05Statement(sql));
                        case ResultSetMetaData value -> migrationGuard(ResultSetMetaData.class, value, loan, null,
                                null, new C05Statement(sql));
                        case DatabaseMetaData value -> migrationGuard(DatabaseMetaData.class, value, loan, null);
                        case Statement value -> migrationGuard(Statement.class, value, loan, null);
                        case null -> null;
                        default -> safeMigrationValue(result);
                    };
                } catch (InvocationTargetException failure) {
                    Throwable cause = failure.getCause();
                    stop.migrationFailure(C05Phase.LOAN_JDBC, operation, sql, cause);
                    if (cause instanceof SQLException exception) {
                        Integer code = diagnosticVendor(exception);
                        throw new SQLException("C05_MIGRATION_JDBC_FAILED", diagnosticState(exception),
                                code == null ? 0 : code);
                    }
                    throw new IllegalStateException("C05_MIGRATION_JDBC_FAILED");
                } catch (SQLException | RuntimeException failure) {
                    stop.migrationFailure(C05Phase.LOAN_JDBC, operation, sql, failure);
                    throw new SQLException("C05_MIGRATION_JDBC_FAILED");
                }
            }
        }));
    }

    private <T> T guarded(Class<T> type, T jdbc) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> {
                    if (stop.stopped() && method.getDeclaringClass() != Object.class) {
                        switch (method.getName()) {
                            case "close" -> {
                                if (jdbc instanceof Connection connection) {
                                    release(connection);
                                    return null;
                                }
                            }
                            case "rollback", "free" -> { }
                            default -> throw stop.rejection();
                        }
                    }
                    switch (method.getName()) {
                        case "unwrap", "abort" ->
                                throw new SQLFeatureNotSupportedException("DATABASE_UNWRAP_REJECTED");
                        case "setCatalog", "setSchema", "setTransactionIsolation", "setNetworkTimeout" ->
                                throw new SQLFeatureNotSupportedException("DATABASE_SESSION_CHANGE_REJECTED");
                        case "isWrapperFor" -> { return false; }
                        case "toString" -> { return type.getSimpleName(); }
                        case "equals" -> { return proxy == args[0]; }
                        case "hashCode" -> { return System.identityHashCode(proxy); }
                        default -> { }
                    }
                    if ("setQueryTimeout".equals(method.getName())
                            && ((int) args[0] <= 0 || (int) args[0] > 5)) {
                        throw new SQLFeatureNotSupportedException("DATABASE_QUERY_TIMEOUT_REJECTED");
                    }
                    try (var operation = switch (method.getName()) {
                        case "close", "rollback", "free" -> null;
                        default -> method.getDeclaringClass() == Object.class ? null : stop.admit();
                    }) {
                        if (operation != null) operation.delegate();
                        Object result = method.invoke(jdbc, args);
                        if (jdbc instanceof Connection && result instanceof Statement statement) {
                            try {
                                statement.setQueryTimeout(5);
                            } catch (SQLException | RuntimeException failure) {
                                try {
                                    statement.close();
                                } catch (SQLException | RuntimeException releaseFailure) {
                                    release((Connection) jdbc);
                                }
                                throw new SQLException("DATABASE_QUERY_TIMEOUT_FAILED");
                            }
                        }
                        return switch (result) {
                            case Connection value -> guarded(Connection.class, value);
                            case CallableStatement value -> guarded(CallableStatement.class, value);
                            case PreparedStatement value -> guarded(PreparedStatement.class, value);
                            case Statement value -> guarded(Statement.class, value);
                            case DatabaseMetaData value -> guarded(DatabaseMetaData.class, value);
                            case ResultSet value -> guarded(ResultSet.class, value);
                            case ResultSetMetaData value -> guarded(ResultSetMetaData.class, value);
                            case ParameterMetaData value -> guarded(ParameterMetaData.class, value);
                            case Array value -> guarded(Array.class, value);
                            case Blob value -> guarded(Blob.class, value);
                            case NClob value -> guarded(NClob.class, value);
                            case Clob value -> guarded(Clob.class, value);
                            case Ref value -> guarded(Ref.class, value);
                            case SQLXML value -> guarded(SQLXML.class, value);
                            case null -> null;
                            default -> safeValue(result);
                        };
                    } catch (InvocationTargetException failure) {
                        if ("close".equals(method.getName()) && jdbc instanceof Connection connection) {
                            release(connection);
                        }
                        if (failure.getCause() instanceof SQLException sql) {
                            if ("setClientInfo".equals(method.getName())) {
                                throw new java.sql.SQLClientInfoException();
                            }
                            String state = sql.getSQLState();
                            if (sql instanceof java.sql.SQLTimeoutException) {
                                throw new java.sql.SQLTimeoutException("DATABASE_JDBC_TIMEOUT",
                                        safeState(state), sql.getErrorCode());
                            }
                            throw new SQLException("DATABASE_JDBC_FAILED",
                                    safeState(state), sql.getErrorCode());
                        }
                        throw new IllegalStateException("DATABASE_JDBC_FAILED");
                    } catch (RuntimeException failure) {
                        throw new IllegalStateException("DATABASE_JDBC_FAILED");
                    }
                }));
    }

    private static String safeState(String state) {
        return state != null && state.matches("[A-Z0-9]{5}") ? state : null;
    }

    static String diagnosticState(SQLException failure) {
        try {
            return safeState(failure.getSQLState());
        } catch (RuntimeException rejected) {
            return null;
        }
    }

    static Integer diagnosticVendor(SQLException failure) {
        try {
            return failure.getErrorCode();
        } catch (RuntimeException rejected) {
            return null;
        }
    }

    private static Object safeMigrationValue(Object value) throws MigrationRejected {
        try {
            return safeValue(value);
        } catch (SQLFeatureNotSupportedException | RuntimeException rejected) {
            throw new MigrationRejected(value instanceof java.sql.SQLWarning
                    ? C05Reason.WARNING_VALUE : C05Reason.UNSUPPORTED_VALUE);
        }
    }

    private static Object safeValue(Object value) throws SQLFeatureNotSupportedException {
        Class<?> type = value.getClass();
        if (type.getClassLoader() == null && !Proxy.isProxyClass(type)
                && (value instanceof String || value instanceof Boolean || value instanceof Number
                || value instanceof java.util.Date || value instanceof java.time.temporal.TemporalAccessor
                || value instanceof byte[] || value instanceof int[] || value instanceof long[]
                || value instanceof String[] || value instanceof java.net.URL)) {
            return value;
        }
        if (type == java.sql.Date.class || type == java.sql.Time.class || type == java.sql.Timestamp.class) {
            return value;
        }
        if (value instanceof InputStream input) {
            return new InputStream() {
                @Override public int read() throws IOException {
                    return withDriverStream(input::read);
                }
                @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                    java.util.Objects.checkFromIndexSize(offset, length, buffer.length);
                    return withDriverStream(() -> input.read(buffer, offset, length));
                }
                @Override public void close() throws IOException {
                    withDriverStream(() -> { input.close(); return 0; });
                }
            };
        }
        if (value instanceof Reader reader) {
            return new Reader() {
                @Override public int read(char[] buffer, int offset, int length) throws IOException {
                    java.util.Objects.checkFromIndexSize(offset, length, buffer.length);
                    return withDriverStream(() -> reader.read(buffer, offset, length));
                }
                @Override public boolean ready() throws IOException {
                    return withDriverStream(reader::ready);
                }
                @Override public void close() throws IOException {
                    withDriverStream(() -> { reader.close(); return 0; });
                }
            };
        }
        if (value instanceof OutputStream output) {
            return new OutputStream() {
                @Override public void write(int b) throws IOException {
                    withDriverStream(() -> { output.write(b); return null; });
                }
                @Override public void write(byte[] buffer, int offset, int length) throws IOException {
                    java.util.Objects.checkFromIndexSize(offset, length, buffer.length);
                    withDriverStream(() -> { output.write(buffer, offset, length); return null; });
                }
                @Override public void flush() throws IOException {
                    withDriverStream(() -> { output.flush(); return null; });
                }
                @Override public void close() throws IOException {
                    withDriverStream(() -> { output.close(); return null; });
                }
            };
        }
        if (value instanceof Writer writer) {
            return new Writer() {
                @Override public void write(char[] buffer, int offset, int length) throws IOException {
                    java.util.Objects.checkFromIndexSize(offset, length, buffer.length);
                    withDriverStream(() -> { writer.write(buffer, offset, length); return null; });
                }
                @Override public void flush() throws IOException {
                    withDriverStream(() -> { writer.flush(); return null; });
                }
                @Override public void close() throws IOException {
                    withDriverStream(() -> { writer.close(); return null; });
                }
            };
        }
        if (value instanceof java.sql.SQLWarning warning) {
            var seen = java.util.Collections.newSetFromMap(
                    new java.util.IdentityHashMap<java.sql.SQLWarning, Boolean>());
            var safe = safeWarning(warning);
            var tail = safe;
            seen.add(warning);
            while (seen.size() < 64 && (warning = warning.getNextWarning()) != null && seen.add(warning)) {
                var next = safeWarning(warning);
                tail.setNextWarning(next);
                tail = next;
            }
            return safe;
        }
        if (type == Object[].class) {
            Object[] copy = ((Object[]) value).clone();
            for (int i = 0; i < copy.length; i++) {
                if (copy[i] != null) {
                    copy[i] = safeValue(copy[i]);
                }
            }
            return copy;
        }
        throw new SQLFeatureNotSupportedException("DATABASE_JDBC_VALUE_REJECTED");
    }

    private static java.sql.SQLWarning safeWarning(java.sql.SQLWarning warning) {
        return new java.sql.SQLWarning("DATABASE_JDBC_WARNING",
                safeState(warning.getSQLState()), warning.getErrorCode());
    }

    @FunctionalInterface
    private interface StreamOperation<T> {
        T run() throws IOException;
    }

    private static <T> T withDriverStream(StreamOperation<T> operation) throws IOException {
        try {
            return operation.run();
        } catch (IOException | RuntimeException failure) {
            throw new IOException("DATABASE_JDBC_STREAM_FAILED");
        }
    }

    private void release(Connection connection) throws SQLException {
        boolean evictionFailed = false;
        try {
            evict.accept(connection);
        } catch (RuntimeException failure) {
            evictionFailed = true;
            if (c05Migration) stop.migrationFailed(C05Phase.RETURN, C05Kind.LIBRARY_INTERNAL, C05Jdbc.CLOSE,
                    C05Sql.NONE, C05Reason.CLEANUP_FAILED);
            stop.releaseFailed();
            try {
                close();
            } catch (RuntimeException shutdownFailure) {
                // The closed flag is set even if Hikari could not stop.
            }
        } finally {
            try {
                connection.close();
            } catch (SQLException | RuntimeException failure) {
                if (c05Migration) stop.migrationFailure(C05Phase.RETURN, C05Jdbc.CLOSE, C05Sql.NONE, failure);
                stop.releaseFailed();
                try {
                    close();
                } catch (RuntimeException shutdownFailure) {
                    // Keep the primary error and block subsequent loans.
                }
                throw new SQLException("DATABASE_CONNECTION_RELEASE_FAILED");
            }
        }
        if (evictionFailed) {
            throw new SQLException("DATABASE_CONNECTION_RELEASE_FAILED");
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        throw new SQLFeatureNotSupportedException("DATABASE_CREDENTIAL_OVERRIDE_REJECTED");
    }

    @Override
    public <T> T unwrap(Class<T> type) throws SQLException {
        throw new SQLFeatureNotSupportedException("DATABASE_UNWRAP_REJECTED");
    }

    @Override
    public boolean isWrapperFor(Class<?> type) {
        return false;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            shutdown.run();
        } catch (DatabaseConnectionFactory.C05SourceFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new IllegalStateException("DATABASE_POOL_SHUTDOWN_FAILED");
        }
    }
}
