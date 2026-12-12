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

    static final class Stop {
        enum Admission { CONNECT, HANDOFF, OTHER }
        private String reason;
        private boolean retiring;
        private int pending;
        private final Consumer<Admission> onAdmission;

        Stop() { this(null); }
        Stop(Consumer<Admission> onAdmission) { this.onAdmission = onAdmission; }

        void physicalCloseFailed(Throwable failure) {
            String phase = failure instanceof DatabaseSessionValidator.Rejected
                    ? failure.getMessage() : "INSPECTION_FAILED";
            stop("DATABASE_PHYSICAL_CLOSE_FAILED:" + phase);
        }

        void releaseFailed() { stop("DATABASE_CONNECTION_RELEASE_FAILED"); }
        void migrationFailed() { stop("C05_MIGRATION_STOPPED"); }
        synchronized void retireMigration() { retiring = true; }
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
        try {
            connection = open.get();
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
            if (c05Migration) stop.migrationFailed();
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
        if (c05Migration) stop.migrationFailed();
    }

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
                        if ("close".equals(name) || "abort".equals(name) || "isClosed".equals(name)) {
                            stop.releaseFailed();
                        } else {
                            stop.migrationFailed();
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
    private static final String ACQUIRE_LOCK = "SELECT GET_LOCK(?,10)";
    private static final String LOCK_NAME = "Flyway-(?:0|-?[1-9][0-9]{0,9})";
    private static final Pattern RELEASE_LOCK = Pattern.compile("SELECT RELEASE_LOCK\\('(" + LOCK_NAME + ")'\\)");
    private static final Pattern NAMED_LOCK = Pattern.compile(LOCK_NAME);

    private enum MigrationState { AUTOCOMMIT, TRANSACTION, ENDED }

    private final class MigrationLoan {
        private final Connection connection;
        private MigrationState state = MigrationState.AUTOCOMMIT;
        private boolean returned;
        private final Map<String, Integer> locks = new HashMap<>();
        private int unreadLocks;

        MigrationLoan(Connection connection) { this.connection = connection; }

        void check() throws SQLException {
            if (state == MigrationState.ENDED) throw new SQLException("C05_TRANSACTION_ENDED");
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
            if (desired && state != MigrationState.ENDED) throw new SQLException("C05_TRANSACTION_UNRESOLVED");
            if (!desired) check();
            else {
                stop.beginMigrationJdbc();
                if (connection.getAutoCommit()) throw new SQLException("C05_TRANSACTION_STATE");
            }
            try (var mutation = stop.admit()) {
                mutation.delegateMigration();
                connection.setAutoCommit(desired);
            }
            state = desired ? MigrationState.AUTOCOMMIT : MigrationState.TRANSACTION;
            check();
        }

        void finishTransaction(boolean commit) throws SQLException {
            if (state != MigrationState.TRANSACTION) throw new SQLException("C05_TRANSACTION_STATE");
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
                        throw new SQLException("C05_MIGRATION_RETURN_STATE");
                    }
                    check();
                    stop.beginMigrationJdbc();
                    connection.close();
                    if (!connection.isClosed()) throw new SQLException("C05_MIGRATION_RETURN_OPEN");
                    if (stop.stopped()) throw stop.rejection();
                } catch (SQLException | RuntimeException failure) {
                    stop.migrationFailed();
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
            throw new SQLException("C05_MIGRATION_LOCK_RESULT");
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

    private <T> T migrationGuard(Class<T> type, T jdbc, MigrationLoan loan, NamedLock lock) {
        return migrationGuard(type, jdbc, loan, lock, null);
    }

    private <T> T migrationGuard(Class<T> type, T jdbc, MigrationLoan loan, NamedLock lock, LockResult lockResult) {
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
                if ("close".equals(name) && connection) {
                    loan.closeLoan();
                    return null;
                }
                if ("isClosed".equals(name) && connection) {
                    try {
                        return loan.returned || loan.connection.isClosed();
                    } catch (SQLException | RuntimeException failure) {
                        stop.migrationFailed();
                        throw new SQLException("C05_MIGRATION_LOAN_STATE");
                    }
                }
                if ("isWrapperFor".equals(name)) return false;
                boolean cleanup = "close".equals(name) || "free".equals(name)
                        || (connection && "rollback".equals(name) && method.getParameterCount() == 0);
                if (loan.returned && !cleanup) throw new SQLException("C05_MIGRATION_LOAN_CLOSED");
                if (closed.get() && !cleanup) throw new SQLException("C05_MIGRATION_SOURCE_CLOSED");
                try (var permit = cleanup ? null : stop.admit()) {
                    if (permit != null) {
                        if (loan.state == MigrationState.ENDED && !(connection
                                && ("getAutoCommit".equals(name)
                                    || ("setAutoCommit".equals(name) && Boolean.TRUE.equals(args[0]))))) {
                            throw new SQLException("C05_TRANSACTION_ENDED");
                        }
                        permit.delegateMigration();
                    }
                    switch (name) {
                        case "setCatalog":
                            if (!C05_SCHEMA.equals(args[0]) || !C05_SCHEMA.equals(expected.schema())) {
                                throw new SQLException("C05_MIGRATION_CATALOG");
                            }
                            loan.check();
                            return null;
                        case "setAutoCommit":
                            loan.changeAutoCommit((boolean) args[0]);
                            return null;
                        case "getAutoCommit":
                            boolean actual = loan.connection.getAutoCommit();
                            if (actual != (loan.state == MigrationState.AUTOCOMMIT)) {
                                throw new SQLException("C05_TRANSACTION_STATE");
                            }
                            return actual;
                        case "commit":
                            loan.finishTransaction(true);
                            return null;
                        case "rollback":
                            if (method.getParameterCount() != 0 || loan.returned) {
                                throw new SQLException("C05_MIGRATION_ROLLBACK");
                            }
                            loan.finishTransaction(false);
                            return null;
                        case "unwrap", "abort", "setSchema", "setTransactionIsolation", "setNetworkTimeout":
                            throw new SQLFeatureNotSupportedException("DATABASE_SESSION_CHANGE_REJECTED");
                        case "setQueryTimeout":
                            if ((int) args[0] <= 0 || (int) args[0] > 5) {
                                throw new SQLFeatureNotSupportedException("DATABASE_QUERY_TIMEOUT_REJECTED");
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
                            throw new SQLException("C05_MIGRATION_LOCK_CALL");
                        }
                        if (lock.acquisition && "setString".equals(name)
                                && (!Integer.valueOf(1).equals(args[0]) || !validLockName(args[1]) || lock.result != null)) {
                            throw new SQLException("C05_MIGRATION_LOCK_PARAMETER");
                        }
                        if ("clearParameters".equals(name)) {
                            if (lock.result != null) throw new SQLException("C05_MIGRATION_LOCK_PARAMETER");
                            if (lock.acquisition) lock.target = null;
                        }
                        if (name.startsWith("set") && method.getDeclaringClass() == PreparedStatement.class
                                && !(lock.acquisition && "setString".equals(name))) {
                            throw new SQLException("C05_MIGRATION_LOCK_PARAMETER");
                        }
                    }
                    if (lock != null && lock.acquisition && "close".equals(name) && lock.result != null
                            && (jdbc instanceof PreparedStatement || lock.result == lockResult)) {
                        if (!lock.result.confirmed) stop.migrationFailed();
                        lock.result = null;
                        loan.unreadLocks--;
                    }
                    if (lockResult != null && !"close".equals(name) && lock.result != lockResult) {
                        throw new SQLException("C05_MIGRATION_LOCK_RESULT_CLOSED");
                    }
                    Object result = method.invoke(jdbc, args);
                    if (connection && result instanceof Statement statement) {
                        try {
                            stop.beginMigrationJdbc();
                            statement.setQueryTimeout(5);
                        } catch (SQLException | RuntimeException failure) {
                            statement.close();
                            throw failure;
                        }
                        String statementSql = "prepareStatement".equals(name) ? (String) args[0] : null;
                        if (statement instanceof CallableStatement) {
                            statement.close();
                            throw new SQLFeatureNotSupportedException("C05_MIGRATION_CALLABLE");
                        }
                        if (statement instanceof PreparedStatement prepared) {
                            return migrationGuard(PreparedStatement.class, prepared, loan, namedLock(statementSql));
                        }
                        return migrationGuard(Statement.class, statement, loan, null);
                    }
                    if (lock != null && lock.acquisition) {
                        if (jdbc instanceof PreparedStatement && "setString".equals(name)) lock.target = (String) args[1];
                        if (jdbc instanceof PreparedStatement && "executeQuery".equals(name)) {
                            if (!(result instanceof ResultSet)) throw new SQLException("C05_MIGRATION_LOCK_RESULT");
                            lock.result = new LockResult();
                            loan.unreadLocks++;
                        }
                        if (jdbc instanceof ResultSet && "next".equals(name)) {
                            if (lockResult == null || lockResult.onRow || !Boolean.TRUE.equals(result)) {
                                throw new SQLException("C05_MIGRATION_LOCK_RESULT");
                            }
                            lockResult.onRow = true;
                        }
                        if (jdbc instanceof ResultSet row && "getInt".equals(name)) {
                            stop.beginMigrationJdbc();
                            if (lockResult == null || !lockResult.onRow || !Integer.valueOf(1).equals(args[0])
                                    || !Integer.valueOf(1).equals(result) || row.wasNull()) {
                                throw new SQLException("C05_MIGRATION_LOCK_RESULT");
                            }
                            if (!lockResult.confirmed) {
                                loan.locks.merge(lock.target, 1, Integer::sum);
                                lockResult.confirmed = true;
                            }
                        }
                    }
                    if (lock != null && !lock.acquisition && "execute".equals(name)) {
                        if (!Boolean.TRUE.equals(result)) {
                            throw new SQLException("C05_MIGRATION_LOCK_RESULT");
                        }
                        stop.beginMigrationJdbc();
                        try (ResultSet row = ((PreparedStatement) jdbc).getResultSet()) {
                            stop.beginMigrationJdbc();
                            if (row == null || !row.next()) throw new SQLException("C05_MIGRATION_LOCK_RESULT");
                            stop.beginMigrationJdbc();
                            requireLockResult(row);
                            stop.beginMigrationJdbc();
                            if (row.next()) throw new SQLException("C05_MIGRATION_LOCK_RESULT");
                        }
                        loan.locks.computeIfPresent(lock.target, (key, count) -> count == 1 ? null : count - 1);
                    }
                    return switch (result) {
                        case Connection ignored -> migrationGuard(Connection.class, loan.connection, loan, null);
                        case ResultSet value -> migrationGuard(ResultSet.class, value, loan, lock,
                                lock == null ? null : lock.result);
                        case ResultSetMetaData value -> migrationGuard(ResultSetMetaData.class, value, loan, null);
                        case DatabaseMetaData value -> migrationGuard(DatabaseMetaData.class, value, loan, null);
                        case Statement value -> migrationGuard(Statement.class, value, loan, null);
                        case null -> null;
                        default -> safeValue(result);
                    };
                } catch (InvocationTargetException failure) {
                    Throwable cause = failure.getCause();
                    stop.migrationFailed();
                    if (cause instanceof SQLException exception) {
                        throw new SQLException("C05_MIGRATION_JDBC_FAILED", safeState(exception.getSQLState()),
                                exception.getErrorCode());
                    }
                    throw new IllegalStateException("C05_MIGRATION_JDBC_FAILED");
                } catch (SQLException | RuntimeException failure) {
                    stop.migrationFailed();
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
        } catch (RuntimeException failure) {
            throw new IllegalStateException("DATABASE_POOL_SHUTDOWN_FAILED");
        }
    }
}
