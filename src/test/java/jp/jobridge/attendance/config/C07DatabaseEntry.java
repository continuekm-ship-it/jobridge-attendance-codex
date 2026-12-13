package jp.jobridge.attendance.config;

import java.sql.SQLException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Manually approved test-only entry for IMP01-T17 through T19. */
public final class C07DatabaseEntry {
    private static final String[] ARGS = {"--c07-t17-t19", "--target=test"};
    static final String APPROVAL = "APPROVE C07 T17-T19 TEST C06 RETAINED EXCLUSIVE";
    private static final Pattern RUN_ID = Pattern.compile("C07-[A-Z0-9][A-Z0-9-]{0,47}");

    static final String VERSION = "SELECT version FROM users WHERE id=?";
    static final String OPTIMISTIC_UPDATE = "UPDATE users SET version=version+1 WHERE id=? AND version=1";
    static final String LOCK_UPDATE = "UPDATE users SET version=version+1 WHERE id=?";
    static final String USER_LOCK = "SELECT id FROM users WHERE id=? FOR UPDATE";
    static final String ACTIVE_ATTENDANCE =
            "SELECT COUNT(*) FROM attendance WHERE user_id=? AND attendance_date=? AND active_slot=1";
    static final String CREATE_HISTORY =
            "SELECT COUNT(*) FROM attendance_history WHERE attendance_id=? AND operation_type='CREATE'";

    static final List<C06DatabaseEntry.Case> CASES = List.of(
            new C06DatabaseEntry.Case("T17", "t17OptimisticLock", FoundationDatabaseIT::t17OptimisticLock),
            new C06DatabaseEntry.Case("T18", "t18RowLockAndRegistration", FoundationDatabaseIT::t18RowLockAndRegistration),
            new C06DatabaseEntry.Case("T19", "t19LockTimeout", FoundationDatabaseIT::t19LockTimeout),
            new C06DatabaseEntry.Case("T19", "t19Deadlock", FoundationDatabaseIT::t19Deadlock));

    private C07DatabaseEntry() { }

    public static void main(String[] args) {
        if (!C06DatabaseEntry.startC07(args)) System.exit(1);
    }

    static boolean matchesArguments(String[] args) { return Arrays.equals(ARGS, args); }

    static boolean matchesRunId(String runId) { return RUN_ID.matcher(runId).matches(); }

    static boolean run(C06DatabaseEntry.Session session) {
        var trial = FoundationDatabaseIT.scoped(session);
        var pre = new C06DatabaseEntry.Case("PRE", "c06_retained_baseline", it -> it.checkC07Retained(0));
        C06DatabaseEntry.timed(session, pre, trial);
        for (int index = 0; index < CASES.size(); index++) {
            var item = CASES.get(index);
            int completed = index + 1;
            if (session.stopped()) {
                session.emit("MANAGEMENT=IMP01-" + item.management() + " CASE_ID=" + item.id() + " VERDICT=NOT_RUN");
            } else {
                C06DatabaseEntry.timed(session, new C06DatabaseEntry.Case(item.management(), item.id(), it -> {
                    item.trial().run(it);
                    session.c07Scope().join();
                    it.checkC07Retained(completed);
                }), trial);
            }
        }
        var post = new C06DatabaseEntry.Case("POST", "c07_retained_final", it -> it.checkC07Retained(CASES.size()));
        if (session.stopped()) session.emit("MANAGEMENT=POST CASE_ID=" + post.id() + " VERDICT=NOT_RUN");
        else C06DatabaseEntry.timed(session, post, trial);
        session.emit("C07_STATUS=" + session.verdict());
        return !session.stopped();
    }

    enum Role { OWNER, FIXTURE, PEER, DEADLOCK_A, DEADLOCK_B }

    private enum Case {
        T17("t17OptimisticLock", 2), T18("t18RowLockAndRegistration", 2),
        TIMEOUT("t19LockTimeout", 1), DEADLOCK("t19Deadlock", 1),
        PRE("c06_retained_baseline", 0), POST("c07_retained_final", 0);

        final String id;
        final int commits;

        Case(String id, int commits) {
            this.id = id;
            this.commits = commits;
        }
    }

    /** One instance per fixed trial. A worker is admitted only while running its assigned task. */
    static final class Scope {
        private final C06DatabaseEntry.Session session;
        private final Thread owner = Thread.currentThread();
        private final Case trial;
        private final ExecutorService executor;
        private final ConcurrentHashMap<Thread, Role> workers = new ConcurrentHashMap<>();
        private final Set<Role> submitted = EnumSet.noneOf(Role.class);
        private final Set<Role> workerLoans = EnumSet.noneOf(Role.class);
        private final Set<Long> connectionIds = new HashSet<>();
        private final CountDownLatch lockCall = new CountDownLatch(1);
        private volatile boolean active = true;
        private volatile boolean fixtureCommitted;
        private boolean fixtureOpened;
        private boolean joined;
        private int commits;
        private long user;
        private long other;
        private long staff;
        private long attendance;
        private long history;

        Scope(C06DatabaseEntry.Session session, String id) {
            this.session = session;
            trial = Arrays.stream(Case.values()).filter(item -> item.id.equals(id)).findFirst().orElseThrow();
            executor = trial.commits == 0 ? null : Executors.newFixedThreadPool(
                    trial == Case.DEADLOCK ? 2 : 1, Thread.ofVirtual().name("c07-worker-", 0).factory());
        }

        boolean admitted(Thread thread) { return active && workers.containsKey(thread); }

        void requireCase(String id) throws SQLException {
            if (Thread.currentThread() != owner || !trial.id.equals(id)) throw session.deny("C07_TRIAL_NOT_APPROVED");
        }

        <T> Future<T> submit(Role role, Callable<T> task) throws SQLException {
            session.check();
            boolean roleAllowed = trial == Case.DEADLOCK
                    ? role == Role.DEADLOCK_A || role == Role.DEADLOCK_B : role == Role.PEER;
            if (Thread.currentThread() != owner || executor == null || joined || !active || !fixtureCommitted
                    || !roleAllowed || !submitted.add(role)) throw session.deny("C07_WORKER_ROLE");
            return executor.submit(() -> {
                Thread worker = Thread.currentThread();
                workers.put(worker, role);
                try {
                    session.check();
                    return task.call();
                } catch (Exception | AssertionError | LinkageError failure) {
                    // A worker interrupted by our own failed-case cleanup is accounted for by join and loan cleanup.
                    session.stop(failure instanceof InterruptedException && !session.stopped());
                    session.c07Failure("WORKER", failure);
                    throw failure;
                } finally {
                    try {
                        session.finishOwnedLoans();
                    } finally {
                        workers.remove(worker);
                    }
                }
            });
        }

        Access access(boolean fixture) throws SQLException {
            Thread thread = Thread.currentThread();
            Role role = thread == owner ? Role.OWNER : workers.get(thread);
            if (!active || role == null) throw session.deny("C07_WORKER_SCOPE");
            if (fixture) {
                if (role != Role.OWNER || fixtureOpened || trial.commits == 0) throw session.deny("C07_FIXTURE_SCOPE");
                fixtureOpened = true;
                role = Role.FIXTURE;
            } else if (role != Role.OWNER) {
                synchronized (workerLoans) {
                    if (!workerLoans.add(role)) throw session.deny("C07_WORKER_LOAN");
                }
            }
            return new Access(this, role);
        }

        synchronized void recordConnection(Access access, long id) throws SQLException {
            if (!connectionIds.add(id)) throw session.deny("C07_PHYSICAL_CONNECTION_ID");
            session.emit("CASE_ID=" + trial.id + " ROLE=" + access.role + " CONNECTION_ID=" + id);
        }

        void awaitLockCall() throws Exception {
            requireCase("t18RowLockAndRegistration");
            if (!lockCall.await(5, TimeUnit.SECONDS)) throw new java.util.concurrent.TimeoutException("C07_LOCK_CALL");
        }

        void join() throws SQLException {
            if (executor != null && !joined) {
                if (session.stopped()) executor.shutdownNow();
                else executor.shutdown();
                try {
                    if (!executor.awaitTermination(5, TimeUnit.SECONDS) || !workers.isEmpty()) {
                        session.stop(true);
                        executor.shutdownNow();
                        throw session.deny("C07_WORKER_TERMINATION");
                    }
                } catch (InterruptedException failure) {
                    executor.shutdownNow();
                    session.stop(true);
                    Thread.currentThread().interrupt();
                    throw session.deny("C07_WORKER_INTERRUPTED");
                }
                joined = true;
                session.emit("CASE_ID=" + trial.id + " WORKERS_TERMINATED=PASS");
            }
        }

        void end() {
            active = false;
            try {
                join();
                if (!session.stopped() && commits != trial.commits) throw session.deny("C07_COMMIT_COUNT");
            } catch (SQLException ignored) {
                // join and deny already record the failed outcome.
            }
        }
    }

    /** Transaction permissions and expected errors belong to this physical loan. */
    static final class Access {
        private final Scope scope;
        private final Role role;
        private final Set<String> changes = new HashSet<>();
        private int successfulUpdates;
        private boolean otherLocked;
        private boolean otherReleased;
        private boolean primaryLocked;
        private boolean expectedUsed;
        boolean rollbackRequired;

        Access(Scope scope, Role role) {
            this.scope = scope;
            this.role = role;
        }

        void before(String sql, Object[] values, boolean transaction) throws SQLException {
            if (values.length == 0) return;
            String table = FoundationDatabaseIT.c07InsertTable(sql);
            if (table != null) {
                boolean permitted = switch (table) {
                    case "users" -> role == Role.FIXTURE && !scope.fixtureCommitted && scope.other == 0;
                    case "staff" -> role == Role.FIXTURE && !scope.fixtureCommitted
                            && scope.user > 0 && scope.other > 0 && scope.staff == 0;
                    case "attendance" -> scope.trial == Case.T18 && role == Role.OWNER && primaryLocked
                            && sameId(values[0], scope.user) && scope.attendance == 0;
                    case "attendance_history" -> scope.trial == Case.T18 && role == Role.OWNER && primaryLocked
                            && sameId(values[0], scope.attendance) && sameId(values[3], scope.staff) && scope.history == 0;
                    default -> false;
                };
                if (!permitted || !transaction || !changes.add(table) && !"users".equals(table)) {
                    throw scope.session.deny("C07_INSERT_SCOPE");
                }
                // Insert values must match the fixed synthetic rows, including RUN_ID and CASE_ID.
                List<Object> expected = FoundationDatabaseIT.c07InsertValues(
                        table, scope.session.runId(), scope.trial.id, scope.user, scope.attendance, scope.staff);
                if (!expected.equals(Arrays.asList(values))) throw scope.session.deny("C07_FIXTURE_VALUES");
                if ("users".equals(table) && scope.user != 0 && successfulUpdates != 1
                        || "users".equals(table) && scope.user == 0 && successfulUpdates != 0) {
                    throw scope.session.deny("C07_GENERATED_KEY_REQUIRED");
                }
                return;
            }
            boolean primary = sameId(values[0], scope.user);
            boolean other = sameId(values[0], scope.other);
            boolean valid = scope.fixtureCommitted && switch (sql) {
                case VERSION -> scope.trial == Case.T17 && primary && role != Role.FIXTURE;
                case OPTIMISTIC_UPDATE -> scope.trial == Case.T17 && primary && transaction
                        && (role == Role.OWNER || role == Role.PEER) && changes.add(sql);
                case LOCK_UPDATE -> transaction && changes.add(sql) && switch (scope.trial) {
                    case TIMEOUT -> role == Role.PEER && other;
                    case DEADLOCK -> role == Role.DEADLOCK_A && primary || role == Role.DEADLOCK_B && other;
                    default -> false;
                };
                case USER_LOCK -> transaction && lockAllowed(primary, other);
                case ACTIVE_ATTENDANCE -> scope.trial == Case.T18 && primary
                        && (role == Role.OWNER || role == Role.PEER && primaryLocked)
                        && FoundationDatabaseIT.c07AttendanceDay().equals(values[1]);
                case CREATE_HISTORY -> scope.trial == Case.T18 && role == Role.OWNER
                        && sameId(values[0], scope.attendance);
                default -> false;
            };
            if (!valid) throw scope.session.deny("C07_OPERATION_SCOPE");
            if (USER_LOCK.equals(sql) && scope.trial == Case.T18 && role == Role.PEER && primary) {
                scope.session.emit("CASE_ID=" + scope.trial.id + " PEER_LOCK_CALL=REACHED");
                scope.lockCall.countDown();
            }
        }

        private boolean lockAllowed(boolean primary, boolean other) {
            return switch (scope.trial) {
                case T18 -> {
                    if (role == Role.PEER && other && !otherLocked) {
                        otherLocked = true;
                        yield true;
                    }
                    if (primary && !primaryLocked && (role == Role.OWNER || role == Role.PEER && otherReleased)) {
                        primaryLocked = true;
                        yield true;
                    }
                    yield false;
                }
                case TIMEOUT -> primary && changes.add(USER_LOCK)
                        && (role == Role.OWNER || role == Role.PEER && successfulUpdates == 1);
                case DEADLOCK -> successfulUpdates == 1 && changes.add(USER_LOCK)
                        && (role == Role.DEADLOCK_A && other || role == Role.DEADLOCK_B && primary);
                default -> false;
            };
        }

        private static boolean sameId(Object value, long expected) {
            return expected > 0 && value instanceof Number number && number.longValue() == expected;
        }

        void changed(String sql, int count) throws SQLException {
            int expected = OPTIMISTIC_UPDATE.equals(sql) && role == Role.PEER ? 0 : 1;
            if (count != expected) throw scope.session.deny("C07_AFFECTED_ROWS");
            successfulUpdates += count;
        }

        void register(String sql, long key) throws SQLException {
            String table = FoundationDatabaseIT.c07InsertTable(sql);
            if (table == null || key <= 0 || FoundationDatabaseIT.isC06RetainedId(table, key)
                    || !scope.session.recordC07Key(table, key)) {
                throw scope.session.deny("C07_GENERATED_KEY");
            }
            switch (table) {
                case "users" -> {
                    if (scope.user == 0) scope.user = key;
                    else if (scope.other == 0 && scope.user != key) scope.other = key;
                    else throw scope.session.deny("C07_GENERATED_KEY");
                }
                case "staff" -> {
                    if (scope.staff != 0) throw scope.session.deny("C07_GENERATED_KEY");
                    scope.staff = key;
                }
                case "attendance" -> {
                    if (scope.attendance != 0) throw scope.session.deny("C07_GENERATED_KEY");
                    scope.attendance = key;
                }
                case "attendance_history" -> {
                    if (scope.history != 0) throw scope.session.deny("C07_GENERATED_KEY");
                    scope.history = key;
                }
                default -> throw scope.session.deny("C07_GENERATED_KEY");
            }
        }

        void authorizeCommit() throws SQLException {
            boolean allowed = role == Role.FIXTURE && !scope.fixtureCommitted && scope.user > 0 && scope.other > 0
                    && scope.staff > 0 && successfulUpdates == 3
                    || role == Role.OWNER && scope.fixtureCommitted && switch (scope.trial) {
                        case T17 -> successfulUpdates == 1;
                        case T18 -> primaryLocked && scope.attendance > 0 && scope.history > 0 && successfulUpdates == 2;
                        default -> false;
                    };
            if (!allowed || scope.commits >= scope.trial.commits) throw scope.session.deny("C07_COMMIT_SCOPE");
            scope.commits++;
        }

        void committed() {
            if (role == Role.FIXTURE) {
                scope.fixtureCommitted = true;
                scope.session.emit("CASE_ID=" + scope.trial.id + " FIXTURE_USERS=" + scope.user + "," + scope.other
                        + " FIXTURE_STAFF=" + scope.staff + " RETAINED=YES");
            } else if (scope.trial == Case.T18) {
                scope.session.emit("CASE_ID=" + scope.trial.id + " RETAINED_ATTENDANCE=" + scope.attendance
                        + " RETAINED_HISTORY=" + scope.history);
            }
        }

        void rolledBack() {
            if (otherLocked) otherReleased = true;
            if (!scope.fixtureCommitted && role == Role.FIXTURE) successfulUpdates = 0;
            if (role == Role.OWNER) {
                primaryLocked = false;
                successfulUpdates = 0;
            }
            // An expected lock failure permits only cleanup for this loan, including after full rollback.
        }

        SQLException expected(String sql, SQLException failure) {
            if (!USER_LOCK.equals(sql) || expectedUsed) return null;
            int vendor = failure.getErrorCode();
            String state = FoundationDatabaseIT.safeState(failure);
            boolean match = switch (scope.trial) {
                case TIMEOUT -> role == Role.PEER && vendor == 1205 && "HY000".equals(state);
                case DEADLOCK -> (role == Role.DEADLOCK_A || role == Role.DEADLOCK_B)
                        && vendor == 1213 && "40001".equals(state);
                default -> false;
            };
            if (!match) return null;
            expectedUsed = true;
            rollbackRequired = true;
            scope.session.emit("CASE_ID=" + scope.trial.id + " ROLE=" + role + " EXPECTED_LOCK_REJECTION=PASS"
                    + " SQLSTATE=" + state + " VENDOR=" + vendor);
            return new SQLException("C07_EXPECTED_LOCK_REJECTION", state, vendor);
        }
    }
}
