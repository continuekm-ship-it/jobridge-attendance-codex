package jp.jobridge.attendance.config;

import java.io.Console;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.sql.Statement;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Manually approved, test-classpath-only entry for the fixed C06 sequence. */
public final class C06DatabaseEntry {
    private static final String[] ARGS = {"--c06-t08-t16", "--target=test"};
    private static final String APPROVAL = "APPROVE C06 T08-T16 TEST EMPTY EXCLUSIVE";
    private static final Pattern RUN_ID = Pattern.compile("C06-[A-Z0-9][A-Z0-9-]{0,47}");
    private static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_test";
    private static final String USER = "jobridge_test_app";
    private static final String VERSION = "10.11.20-MariaDB";
    private static final String DATADIR = "C:\\dev\\codex\\mariadb-isolated\\data\\";
    private static final DatabaseSessionValidator.Expected EXPECTED = new DatabaseSessionValidator.Expected(
            VERSION, "jobridge_attendance_test", USER + "@localhost", DATADIR, DatabaseSessionValidator.SQL_MODES);
    private static final DatabaseSessionValidator.Expected SCHOOL_EXPECTED = new DatabaseSessionValidator.Expected(
            DatabaseEnvironment.SCHOOL_VERSION, "jobridge_attendance_test", USER + "@localhost",
            DatabaseEnvironment.SCHOOL_DATADIR, DatabaseSessionValidator.SQL_MODES, DatabaseEnvironment.SCHOOL);

    private C06DatabaseEntry() { }

    public static void main(String[] args) {
        if (!entry(args, terminal(), C06DatabaseEntry::approvedDriver, System.out::println)) System.exit(1);
    }

    static boolean startC07(String[] args) {
        return entry(args, terminal(), C06DatabaseEntry::approvedDriver, System.out::println, true);
    }

    private static Terminal terminal() {
        Console console = System.console();
        return console == null || !console.isTerminal() ? null : new Terminal() {
            @Override public String line(String prompt) { return console.readLine("%s", prompt); }
            @Override public char[] password() { return console.readPassword("%s", "Test app password: "); }
        };
    }

    interface Terminal {
        String line(String prompt);
        char[] password();
    }

    // The real Driver supplier is private and selected only by main. Tests inject a fake via reflection.
    private static boolean entry(String[] args, Terminal terminal, Supplier<Driver> driver, Consumer<String> evidence) {
        return entry(args, terminal, driver, evidence, false);
    }

    private static boolean entry(String[] args, Terminal terminal, Supplier<Driver> driver, Consumer<String> evidence,
            boolean c07) {
        char[] password = null;
        String entry = c07 ? "C07" : "C06";
        String approval = c07 ? C07DatabaseEntry.APPROVAL : APPROVAL;
        boolean school = args != null && args.length == 3 && "--environment=school".equals(args[2]);
        String[] baseArgs = school ? Arrays.copyOf(args, 2) : args;
        var expected = school ? SCHOOL_EXPECTED : EXPECTED;
        if (school) approval = c07 ? "APPROVE SCHOOL C07 T17-T19 TEST C06 RETAINED EXCLUSIVE"
                : "APPROVE SCHOOL C06 T08-T16 TEST EMPTY EXCLUSIVE";
        try {
            if (!(c07 ? C07DatabaseEntry.matchesArguments(baseArgs) : Arrays.equals(baseArgs, ARGS))) {
                return reject(evidence, entry, "ARGUMENTS");
            }
            if (terminal == null) return reject(evidence, entry, "CONSOLE_REQUIRED");
            String runId = terminal.line("RUN_ID: ");
            if (runId == null || !(c07 ? C07DatabaseEntry.matchesRunId(runId) : RUN_ID.matcher(runId).matches())) {
                return reject(evidence, entry, "RUN_ID");
            }
            if (!expected.version().equals(terminal.line("Administrator-verified MariaDB version: "))) {
                return reject(evidence, entry, "TARGET");
            }
            String directory = terminal.line("Administrator-verified datadir: ");
            if (!(school ? DatabaseEnvironment.SCHOOL.matchesSchoolDirectory(directory) : DATADIR.equals(directory))) {
                return reject(evidence, entry, "TARGET");
            }
            if (!approval.equals(terminal.line("Enter " + approval + ": "))) {
                return reject(evidence, entry, "APPROVAL_REQUIRED");
            }
            Driver approved = driver.get();
            password = terminal.password();
            if (password == null || password.length == 0) return reject(evidence, entry, "PASSWORD_REQUIRED");
            var session = new Session(approved, password, runId, evidence, c07, expected);
            return c07 ? C07DatabaseEntry.run(session) : run(session);
        } catch (RuntimeException | LinkageError failure) {
            String reason = c07 && failure instanceof LinkageError ? "ENTRY_LINKAGE" : "ENTRY_STOPPED";
            return reject(evidence, entry, reason);
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
    }

    private static Driver approvedDriver() {
        requireQuietDriver(System::getProperty);
        return new org.mariadb.jdbc.Driver();
    }

    static void requireQuietDriver(Function<String, String> property) {
        // Connector/J 3.5.11 selects its no-op logger before consulting any fallback provider.
        if (!"true".equals(property.apply("mariadb.logging.disable"))
                || List.of("mariadb.logging.slf4j.enable", "mariadb.logging.fallback",
                        "mariadb.logging.debug").stream().anyMatch(name -> property.apply(name) != null)) {
            throw new IllegalStateException("C06_LOGGING");
        }
    }

    private static boolean reject(Consumer<String> evidence, String entry, String reason) {
        evidence.accept(entry + "_STATUS=FAIL REASON=" + entry + "_" + reason);
        return false;
    }

    @FunctionalInterface
    interface Trial { void run(FoundationDatabaseIT cases) throws Exception; }

    record Case(String management, String id, Trial trial) { }

    static final List<Case> CASES = List.of(
            new Case("T08", "t08ForeignKeysAndRestrict", FoundationDatabaseIT::t08ForeignKeysAndRestrict),
            new Case("T08", "t08AllForeignKeyDefinitions", FoundationDatabaseIT::t08AllForeignKeyDefinitions),
            new Case("T08", "t08AllMissingParents", FoundationDatabaseIT::t08AllMissingParents),
            new Case("T09", "t09_users", FoundationDatabaseIT::t09_users),
            new Case("T09", "t09_staff", FoundationDatabaseIT::t09_staff),
            new Case("T09", "t09_terminals", FoundationDatabaseIT::t09_terminals),
            new Case("T09", "t09_user_schedules", FoundationDatabaseIT::t09_user_schedules),
            new Case("T09", "t09_daily_schedules", FoundationDatabaseIT::t09_daily_schedules),
            new Case("T09", "t09_user_status_history", FoundationDatabaseIT::t09_user_status_history),
            new Case("T09", "t09_attendance", FoundationDatabaseIT::t09_attendance),
            new Case("T09", "t09_attendance_history", FoundationDatabaseIT::t09_attendance_history),
            new Case("T09", "t09_qr_credentials", FoundationDatabaseIT::t09_qr_credentials),
            new Case("T09", "t09_qr_requests", FoundationDatabaseIT::t09_qr_requests),
            new Case("T09", "t09_qr_scan_state", FoundationDatabaseIT::t09_qr_scan_state),
            new Case("T09", "t09_operation_logs", FoundationDatabaseIT::t09_operation_logs),
            new Case("T09", "t09_settings", FoundationDatabaseIT::t09_settings),
            new Case("T09", "t09_backup_history", FoundationDatabaseIT::t09_backup_history),
            new Case("T09", "t09AdditionalMasterAndScheduleCases", FoundationDatabaseIT::t09AdditionalMasterAndScheduleCases),
            new Case("T09", "t09AdditionalAttendanceAndHistoryCases",
                    FoundationDatabaseIT::t09AdditionalAttendanceAndHistoryCases),
            new Case("T09", "t09AdditionalQrAndOperationCases", FoundationDatabaseIT::t09AdditionalQrAndOperationCases),
            new Case("T10", "t10Boundaries", FoundationDatabaseIT::t10Boundaries),
            new Case("T10", "t10AdditionalBoundaries", FoundationDatabaseIT::t10AdditionalBoundaries),
            new Case("T11", "t11ActiveAttendanceUnique", FoundationDatabaseIT::t11ActiveAttendanceUnique),
            new Case("T12", "t12RestoreConflict", FoundationDatabaseIT::t12RestoreConflict),
            new Case("T13", "t13ActiveQrUnique", FoundationDatabaseIT::t13ActiveQrUnique),
            new Case("T14", "t14CommitAcrossConnections", FoundationDatabaseIT::t14CommitAcrossConnections),
            new Case("T15", "t15FullRollback", FoundationDatabaseIT::t15FullRollback),
            new Case("T16", "t16AtomicHistoryFullRollback", FoundationDatabaseIT::t16AtomicHistoryFullRollback));

    private static boolean run(Session session) {
        return runCases(session, FoundationDatabaseIT.scoped(session));
    }

    private static boolean runCases(Session session, FoundationDatabaseIT trial) {
        timed(session, new Case("PRE", "exclusive_empty_schema", it -> it.checkRetained(false)), trial);
        for (Case item : CASES) {
            if (session.stopped.get()) session.emit("MANAGEMENT=IMP01-" + item.management + " CASE_ID=" + item.id
                    + " VERDICT=NOT_RUN");
            else timed(session, item, trial);
        }
        for (String excluded : List.of("T17", "T18", "T19")) session.emit("MANAGEMENT=" + excluded + " VERDICT=NOT_RUN");
        if (!session.stopped.get()) {
            timed(session, new Case("POST", "retained_fixture_counts", it -> it.checkRetained(true)), trial);
        } else session.emit("MANAGEMENT=POST CASE_ID=retained_fixture_counts VERDICT=NOT_RUN");
        session.emit("C06_STATUS=" + (session.unknown.get() ? "UNKNOWN" : session.stopped.get() ? "FAIL" : "PASS"));
        return !session.stopped.get();
    }

    static void timed(Session session, Case item, FoundationDatabaseIT trial) {
        String label = "MANAGEMENT=" + (item.management.startsWith("T") ? "IMP01-" : "")
                + item.management + " CASE_ID=" + item.id;
        long start = System.nanoTime();
        session.emit(label + " START=" + Instant.now() + " EXPECTED=PASS");
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        var future = executor.submit(() -> {
            session.start(item);
            try {
                item.trial.run(trial);
                return null;
            } catch (Exception | AssertionError | LinkageError failure) {
                session.stop(session.c07() && (failure instanceof TimeoutException || failure instanceof InterruptedException));
                if (session.c07()) session.c07Failure("TRIAL", failure);
                throw new IllegalStateException("TRIAL_FAILED");
            } finally {
                session.finish();
            }
        });
        try {
            if (session.c07()) future.get(remainingNanos(start, 25), TimeUnit.NANOSECONDS);
            else future.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException failure) {
            session.stop(true);
            if (session.c07()) session.c07Failure("CASE_DEADLINE", failure);
            future.cancel(true);
        } catch (InterruptedException failure) {
            session.stop(true);
            future.cancel(true);
            Thread.currentThread().interrupt();
        } catch (ExecutionException failure) {
            session.stop(false);
        } finally {
            executor.shutdownNow();
            try {
                long cleanup = session.c07() ? remainingNanos(start, 30) : TimeUnit.SECONDS.toNanos(12);
                if (!executor.awaitTermination(cleanup, TimeUnit.NANOSECONDS)) {
                    session.stop(true);
                    if (session.c07()) session.c07Diagnostic("CASE_CLEANUP", "OWNER_TERMINATION_UNCONFIRMED");
                }
            } catch (InterruptedException failure) {
                session.stop(true);
                Thread.currentThread().interrupt();
            }
        }
        session.emit(label + " END=" + Instant.now() + " ELAPSED_MS=" + (System.nanoTime() - start) / 1_000_000
                + " VERDICT=" + (session.unknown.get() ? "UNKNOWN" : session.stopped.get() ? "FAIL" : "PASS"));
    }

    private static long remainingNanos(long start, int seconds) {
        return Math.max(0L, TimeUnit.SECONDS.toNanos(seconds) - (System.nanoTime() - start));
    }

    static final class Session {
        private final Driver driver;
        private final char[] password;
        private final String runId;
        private final Consumer<String> evidence;
        private final AtomicBoolean stopped = new AtomicBoolean();
        private final AtomicBoolean unknown = new AtomicBoolean();
        private final AtomicBoolean c07FirstFailure = new AtomicBoolean();
        private final Set<Loan> loans = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final boolean c07;
        private final DatabaseSessionValidator.Expected expectedSession;
        private final java.util.concurrent.Semaphore c07Slots = new java.util.concurrent.Semaphore(3);
        private volatile C07DatabaseEntry.Scope c07Scope;
        private final java.util.Map<String, Set<Long>> c07Generated = new java.util.HashMap<>();
        private volatile Thread owner;
        private String caseId;
        private int commits;
        private String group;
        private Rejection expected;

        private Session(Driver driver, char[] password, String runId, Consumer<String> evidence) {
            this(driver, password, runId, evidence, false);
        }

        private Session(Driver driver, char[] password, String runId, Consumer<String> evidence, boolean c07) {
            this(driver, password, runId, evidence, c07, EXPECTED);
        }

        private Session(Driver driver, char[] password, String runId, Consumer<String> evidence, boolean c07,
                DatabaseSessionValidator.Expected expectedSession) {
            this.driver = driver;
            this.password = password;
            this.c07 = c07;
            this.runId = runId;
            this.evidence = evidence;
            this.expectedSession = expectedSession;
        }

        String runId() { return runId; }

        boolean c07() { return c07; }

        C07DatabaseEntry.Scope c07Scope() throws SQLException {
            check();
            if (c07Scope == null) throw deny("C07_CASE_SCOPE");
            return c07Scope;
        }

        synchronized boolean recordC07Key(String table, long key) {
            return c07Generated.computeIfAbsent(table, ignored -> new HashSet<>()).add(key);
        }

        void c07Failure(String stage, Throwable failure) {
            String kind = switch (failure) {
                case LinkageError ignored -> "LINKAGE";
                case SQLException ignored -> "JDBC";
                case AssertionError ignored -> "ASSERTION";
                case TimeoutException ignored -> "TIMEOUT";
                case InterruptedException ignored -> "INTERRUPTED";
                default -> "UNEXPECTED";
            };
            if (failure instanceof DatabaseSessionValidator.Rejected rejection) {
                c07Diagnostic(stage, rejection.reason().name() + " JDBC_KIND=" + rejection.jdbcKind()
                        + " JDBC_OPERATION=" + rejection.jdbc() + " SQLSTATE=" + rejection.sqlState()
                        + " VENDOR=" + rejection.vendorCode());
            } else if (failure instanceof SQLException sql && sql.getSQLState() != null) {
                c07Diagnostic(stage, kind + " SQLSTATE=" + FoundationDatabaseIT.safeState(sql)
                        + " VENDOR=" + sql.getErrorCode());
            } else {
                c07Diagnostic(stage, kind);
            }
        }

        synchronized void c07Diagnostic(String stage, String reason) {
            emit("CASE_ID=" + caseId + " PHASE=" + stage + " REASON=" + reason
                    + " FIRST=" + c07FirstFailure.compareAndSet(false, true));
        }

        private void start(Case item) {
            owner = Thread.currentThread();
            caseId = item.id;
            group = item.management;
            if (c07) c07Scope = new C07DatabaseEntry.Scope(this, item.id);
            commits = Set.of("T14", "T15", "T16").contains(group) ? 1 : 0;
        }

        private void finish() {
            if (c07) {
                c07Scope.end();
                finishOwnedLoans();
                if (!loans.isEmpty()) stop(true);
                c07Scope = null;
            } else finishOwnedLoans();
            expected = null;
            owner = null;
        }

        void finishOwnedLoans() {
            for (Loan loan : List.copyOf(loans)) {
                if (loan.owner != Thread.currentThread()) continue;
                stop(true);
                if (!loan.closeAttempted) {
                    try { loan.close(); } catch (SQLException failure) { stop(true); }
                }
            }
        }

        synchronized void emit(String fixedEvidence) { evidence.accept("RUN_ID=" + runId + " " + fixedEvidence); }

        boolean stopped() { return stopped.get(); }

        String verdict() { return unknown.get() ? "UNKNOWN" : stopped.get() ? "FAIL" : "PASS"; }

        void stop(boolean uncertain) {
            stopped.set(true);
            if (uncertain) unknown.set(true);
        }

        SQLException deny(String code) {
            stop(false);
            if (c07) c07Diagnostic("GUARD", code);
            return new SQLException(code);
        }

        void check() throws SQLException {
            Thread current = Thread.currentThread();
            var scope = c07Scope;
            if (stopped.get() || current.isInterrupted()
                    || owner != current && (scope == null || !scope.admitted(current))) {
                throw deny(c07 ? "C07_SCOPE_CLOSED" : "C06_SCOPE_CLOSED");
            }
        }

        Connection open() throws SQLException {
            return open(false);
        }

        Connection openFixture() throws SQLException {
            return open(c07);
        }

        private Connection open(boolean fixture) throws SQLException {
            check();
            var access = c07 ? c07Scope.access(fixture) : null;
            if (c07 && !c07Slots.tryAcquire()) throw deny("C07_LOAN_LIMIT");
            var properties = new Properties();
            properties.setProperty("user", USER);
            properties.setProperty("password", new String(password));
            properties.setProperty("connectTimeout", "3000");
            properties.setProperty("socketTimeout", "10000");
            for (String option : List.of("allowMultiQueries", "allowLocalInfile", "createDatabaseIfNotExist",
                    "permitRedirect", "transactionReplay", "dumpQueriesOnException")) {
                properties.setProperty(option, "false");
            }
            Loan loan = null;
            try {
                check();
                Connection raw = driver.connect(expectedSession.environment() == DatabaseEnvironment.HOME
                        ? URL : DatabaseEnvironment.SCHOOL.url("test"), properties);
                if (raw == null) throw deny("C06_CONNECT");
                loan = new Loan(this, raw, access);
                loans.add(loan);
                new DatabaseSessionValidator().initialize(raw, expectedSession, this::check);
                Connection guarded = loan.wrapper();
                loan.id = FoundationDatabaseIT.connectionId(guarded);
                if (loan.id <= 0) throw deny("C06_CONNECTION_ID");
                if (c07) c07Scope.recordConnection(access, loan.id);
                emit("CASE_ID=" + caseId + " CONNECTION_ID=" + loan.id);
                return guarded;
            } catch (SQLException | RuntimeException | LinkageError failure) {
                stop(c07 && failure instanceof SQLException sql && FoundationDatabaseIT.safeState(sql).startsWith("08"));
                if (c07) c07Failure("CONNECT_OR_SESSION", failure);
                if (loan != null) {
                    try { loan.close(); } catch (SQLException cleanup) { stop(true); }
                } else if (c07) c07Slots.release();
                throw new SQLException("C06_CONNECT_OR_SESSION");
            } finally {
                properties.remove("password");
            }
        }

        void withExpected(Set<String> constraints, int[] codes, FoundationDatabaseIT.SqlAction action)
                throws SQLException {
            check();
            if (c07 || expected != null) throw deny("C06_REJECTION_SCOPE");
            expected = new Rejection(constraints, codes);
            try {
                action.run();
            } finally {
                expected = null;
            }
        }

        private SQLException jdbcFailure(Throwable failure, boolean canBeExpected, boolean uncertain) {
            if (failure instanceof SQLException sql) {
                String state = FoundationDatabaseIT.safeState(sql);
                int vendor = sql.getErrorCode();
                String constraint = c07 ? "UNCONFIRMED" : FoundationDatabaseIT.observedConstraint(sql);
                if (canBeExpected && expected != null && expected.matches(state, vendor, constraint)) {
                    return new ExpectedSqlFailure(constraint, state, vendor);
                }
                uncertain |= state.startsWith("08");
                stop(uncertain);
                if (c07) c07Diagnostic(uncertain ? "JDBC_BOUNDARY" : "JDBC",
                        "DRIVER_SQL SQLSTATE=" + state + " VENDOR=" + vendor);
                else emit("CASE_ID=" + caseId + " JDBC=REJECTED SQLSTATE=" + state + " VENDOR=" + vendor
                        + " CONSTRAINT=" + constraint);
            } else {
                stop(uncertain);
                if (c07) c07Failure(uncertain ? "JDBC_BOUNDARY" : "JDBC", failure);
            }
            return new SQLException("C06_JDBC_STOPPED");
        }
    }

    static final class ExpectedSqlFailure extends SQLException {
        private final String constraint;

        private ExpectedSqlFailure(String constraint, String state, int vendor) {
            super("C06_EXPECTED_REJECTION", state, vendor);
            this.constraint = constraint;
        }

        String constraint() { return constraint; }
    }

    record Rejection(Set<String> constraints, int[] vendorCodes) {
        boolean matches(String state, int vendor, String constraint) {
            if (!Arrays.stream(vendorCodes).anyMatch(code -> code == vendor)
                    || !FoundationDatabaseIT.expectedState(vendor, state)) return false;
            // Conversion, length and NOT NULL diagnostics have no named CHECK/FK/UNIQUE.
            if (vendor == 1366 || vendor == 1406 || vendor == 1048) return "UNCONFIRMED".equals(constraint);
            return constraints.contains(constraint) && !"UNCONFIRMED".equals(constraint);
        }
    }

    enum Kind { SELECT, INSERT, UPDATE }
    enum Param {
        NUMBER, TEXT;
        boolean accepts(Object value) {
            return this == NUMBER ? value instanceof Integer || value instanceof Long : value instanceof String;
        }
    }
    record Sql(Kind kind, List<Param> parameters) { }

    private static final class Loan {
        private final Session session;
        private final Connection raw;
        private final Thread owner = Thread.currentThread();
        private final C07DatabaseEntry.Access access;
        private final IdentityHashMap<Savepoint, Savepoint> savepoints = new IdentityHashMap<>();
        private boolean transaction;
        private boolean needsRollback;
        private boolean rollbackUnconfirmed;
        private boolean closed;
        private boolean closeAttempted;
        private long id;

        Loan(Session session, Connection raw, C07DatabaseEntry.Access access) {
            this.session = session;
            this.raw = raw;
            this.access = access;
        }

        private void checkOwner() throws SQLException {
            if (owner != Thread.currentThread()) throw session.deny("C06_LOAN_OWNER");
        }

        private void checkUse() throws SQLException {
            checkOwner();
            session.check();
            if (closed || access != null && access.rollbackRequired) throw session.deny("C06_LOAN_CLOSED");
        }

        Connection wrapper() {
            return proxy(Connection.class, this::invoke);
        }

        private Object invoke(Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("close".equals(name)) { close(); return null; }
            if ("rollback".equals(name)) { rollback(args); return null; }
            checkUse();
            return switch (name) {
                case "prepareStatement" -> {
                    boolean keys = args.length == 2 && Integer.valueOf(Statement.RETURN_GENERATED_KEYS).equals(args[1]);
                    String sqlText = (String) args[0];
                    Sql sql = access == null ? FoundationDatabaseIT.approvedSql(sqlText, keys)
                            : FoundationDatabaseIT.c07Sql(sqlText, keys);
                    if (sql == null || (args.length != 1 && !keys)
                            || (sql.kind != Kind.SELECT && !transaction)) throw session.deny("C06_SQL_NOT_APPROVED");
                    var ps = (PreparedStatement) call(raw, method, args, false, false);
                    try {
                        session.check();
                        ps.setQueryTimeout(5);
                        yield statement(ps, sql, sqlText);
                    } catch (SQLException | RuntimeException failure) {
                        session.stop(false);
                        try { ps.close(); } catch (SQLException | RuntimeException cleanup) { session.stop(true); }
                        throw new SQLException("C06_STATEMENT_SETUP");
                    }
                }
                case "getTransactionIsolation" -> call(raw, method, args, false, false);
                case "setAutoCommit" -> {
                    if (transaction || !Boolean.FALSE.equals(args[0])) throw session.deny("C06_TX_STATE");
                    validate();
                    call(raw, method, args, false, true);
                    transaction = true;
                    validate();
                    yield null;
                }
                case "setSavepoint" -> {
                    if (!transaction || args.length != 0 || access != null) throw session.deny("C06_SAVEPOINT");
                    Savepoint token = proxy(Savepoint.class, (ignored, unused) -> { throw session.deny("C06_SAVEPOINT"); });
                    savepoints.put(token, (Savepoint) call(raw, method, args, false, false));
                    yield token;
                }
                case "releaseSavepoint" -> {
                    Savepoint point = savepoints.remove(args[0]);
                    if (point == null) throw session.deny("C06_SAVEPOINT");
                    call(raw, method, new Object[]{point}, false, true);
                    yield null;
                }
                case "commit" -> {
                    if (!transaction || !savepoints.isEmpty() || access == null && session.commits != 1) {
                        throw session.deny("C06_COMMIT");
                    }
                    if (access != null) access.authorizeCommit();
                    validate();
                    if (access == null) session.commits--;
                    if (access != null) {
                        needsRollback = true;
                        session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " COMMIT=START");
                    }
                    try {
                        call(raw, method, args, false, true);
                    } catch (Throwable failure) {
                        if (access != null) session.c07Diagnostic("COMMIT", "RESULT_UNCONFIRMED");
                        throw failure;
                    }
                    needsRollback = false;
                    if (access != null) access.committed();
                    session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " COMMIT=PASS");
                    validate();
                    yield null;
                }
                default -> throw session.deny("C06_JDBC_METHOD_NOT_APPROVED");
            };
        }

        private void validate() throws SQLException {
            try {
                session.check();
                new DatabaseSessionValidator().validateMigrationLoan(raw, session.expectedSession, !transaction, session::check);
            } catch (SQLException | RuntimeException failure) {
                if (access != null) session.c07Failure("SESSION_BOUNDARY", failure);
                throw session.deny("C06_SESSION");
            }
        }

        private void rollback(Object[] args) throws SQLException {
            checkOwner();
            if (closed || !transaction || access != null && args.length != 0) throw session.deny("C06_ROLLBACK");
            if (rollbackUnconfirmed) throw new SQLException("C06_ROLLBACK_UNCONFIRMED");
            try {
                if (args.length == 0) {
                    needsRollback = false;
                    raw.rollback();
                    if (access != null) access.rolledBack();
                    savepoints.clear();
                    session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " ROLLBACK=PASS");
                    if (!session.stopped()) validate();
                } else {
                    Savepoint point = savepoints.get(args[0]);
                    if (point == null) throw session.deny("C06_SAVEPOINT");
                    raw.rollback(point);
                    session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " SAVEPOINT_ROLLBACK=PASS");
                }
            } catch (SQLException | RuntimeException | LinkageError failure) {
                if (args.length == 0) rollbackUnconfirmed = true;
                session.stop(true);
                if (access != null) session.c07Failure("ROLLBACK", failure);
                throw session.jdbcFailure(failure, false, true);
            }
        }

        private void close() throws SQLException {
            if (closed && access == null) return;
            if (owner != Thread.currentThread() || closeAttempted) {
                session.stop(true);
                throw new SQLException("C06_CLEANUP_ALREADY_ATTEMPTED_OR_WRONG_OWNER");
            }
            if (closed) return;
            closeAttempted = true;
            boolean safe = true;
            if (needsRollback) {
                needsRollback = false;
                try {
                    raw.rollback();
                    if (access != null) session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " ROLLBACK=PASS");
                } catch (SQLException | RuntimeException | LinkageError failure) { safe = false; }
            }
            try {
                raw.close();
                closed = raw.isClosed();
            } catch (SQLException | RuntimeException | LinkageError failure) {
                safe = false;
            }
            if (closed) {
                session.loans.remove(this);
                if (access != null) session.c07Slots.release();
            }
            if (!safe || !closed) {
                session.stop(true);
                if (access != null) session.c07Diagnostic("CLOSE", "CLEANUP_UNCONFIRMED");
                session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " CLEANUP=UNKNOWN");
                throw new SQLException("C06_CLEANUP");
            }
            session.emit("CASE_ID=" + session.caseId + " CONNECTION_ID=" + id + " CLOSE=PASS");
        }

        private PreparedStatement statement(PreparedStatement rawStatement, Sql sql, String sqlText) {
            Set<Integer> bound = new HashSet<>();
            Object[] values = access == null ? null : new Object[sql.parameters.size()];
            var executed = new AtomicBoolean();
            boolean[] keysRead = {false};
            return proxy(PreparedStatement.class, (method, args) -> {
                String name = method.getName();
                if ("close".equals(name)) return cleanup(rawStatement, method, args);
                checkUse();
                return switch (name) {
                    case "setQueryTimeout" -> {
                        if (!Integer.valueOf(5).equals(args[0])) throw session.deny("C06_QUERY_TIMEOUT");
                        yield null; // Fixed on the physical statement before handoff.
                    }
                    case "setObject" -> {
                        int i = (Integer) args[0];
                        if (executed.get() || args.length != 2 || i <= 0 || i > sql.parameters.size()
                                || !bound.add(i) || !(args[1] == null && sql.kind == Kind.INSERT
                                        || sql.parameters.get(i - 1).accepts(args[1]))) {
                            throw session.deny("C06_PARAMETER_NOT_APPROVED");
                        }
                        if (values != null) values[i - 1] = args[1];
                        yield call(rawStatement, method, args, false, false);
                    }
                    case "executeQuery", "executeUpdate" -> {
                        boolean query = "executeQuery".equals(name);
                        if (args.length != 0 || query != (sql.kind == Kind.SELECT) || bound.size() != sql.parameters.size()
                                || !executed.compareAndSet(false, true)) throw session.deny("C06_EXECUTE_NOT_APPROVED");
                        if (access != null) {
                            access.before(sqlText, values, transaction);
                            session.check();
                        }
                        if (transaction) needsRollback = true;
                        Object result = call(rawStatement, method, args, !query, false, sqlText);
                        if (access != null && !query) access.changed(sqlText, (Integer) result);
                        yield query ? resultSet((ResultSet) result, null) : result;
                    }
                    case "getGeneratedKeys" -> {
                        if (!executed.get() || sql.kind != Kind.INSERT || access != null && keysRead[0]) {
                            throw session.deny("C06_GENERATED_KEYS");
                        }
                        keysRead[0] = true;
                        yield resultSet((ResultSet) call(rawStatement, method, args, false, false),
                                access == null ? null : sqlText);
                    }
                    default -> throw session.deny("C06_JDBC_METHOD_NOT_APPROVED");
                };
            });
        }

        private ResultSet resultSet(ResultSet rows, String generated) throws SQLException {
            if (rows == null) throw session.deny("C06_RESULT_REQUIRED");
            return proxy(ResultSet.class, (method, args) -> {
                String name = method.getName();
                if ("close".equals(name)) return cleanup(rows, method, args);
                checkUse();
                if (generated != null && "getLong".equals(name) && args.length == 1 && Integer.valueOf(1).equals(args[0])) {
                    long key = (Long) call(rows, method, args, false, false);
                    boolean malformed;
                    try {
                        malformed = rows.wasNull() || rows.next();
                    } catch (SQLException | RuntimeException | LinkageError failure) {
                        throw session.jdbcFailure(failure, false, false);
                    }
                    if (malformed) throw session.deny("C07_GENERATED_KEY_RESULT");
                    access.register(generated, key);
                    return key;
                }
                if ("getMetaData".equals(name)) {
                    var meta = (ResultSetMetaData) call(rows, method, args, false, false);
                    if (meta == null) throw session.deny("C06_RESULT_METADATA");
                    return proxy(ResultSetMetaData.class, (accessor, inputs) -> {
                        checkUse();
                        if (!"getColumnCount".equals(accessor.getName())) throw session.deny("C06_RESULT_METADATA");
                        return call(meta, accessor, inputs, false, false);
                    });
                }
                if ("next".equals(name) || "wasNull".equals(name)
                        || (Set.of("getLong", "getString").contains(name) && args.length == 1
                                && args[0] instanceof Integer index && index > 0 && index <= 23)) {
                    return call(rows, method, args, false, false);
                }
                throw session.deny("C06_RESULT_ACCESS");
            });
        }

        private Object cleanup(Object target, Method method, Object[] args) throws Throwable {
            checkOwner();
            return call(target, method, args, false, true);
        }

        private Object call(Object target, Method method, Object[] args, boolean expected, boolean uncertain)
                throws Throwable {
            return call(target, method, args, expected, uncertain, null);
        }

        private Object call(Object target, Method method, Object[] args, boolean expected, boolean uncertain,
                String sqlText) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException failure) {
                Throwable cause = failure.getCause();
                if (access != null && cause instanceof SQLException sql) {
                    SQLException rejection = access.expected(sqlText, sql);
                    if (rejection != null) throw rejection;
                }
                throw session.jdbcFailure(cause, expected, uncertain);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                throw session.jdbcFailure(failure, false, uncertain);
            }
        }
    }

    @FunctionalInterface
    private interface Dispatch { Object invoke(Method method, Object[] args) throws Throwable; }

    private static <T> T proxy(Class<T> type, Dispatch dispatch) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    default -> "C06GuardedJdbc";
                };
            }
            return dispatch.invoke(method, args == null ? new Object[0] : args);
        }));
    }
}
