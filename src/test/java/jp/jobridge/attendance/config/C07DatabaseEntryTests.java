package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class C07DatabaseEntryTests {
    private static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_test";
    private static final String[] ARGS = {"--c07-t17-t19", "--target=test"};
    private static final String RUN = "C07-FAKE";
    private static final String VERSION = "10.11.20-MariaDB";
    private static final String DATADIR = "C:\\dev\\codex\\mariadb-isolated\\data\\";
    private static final String SECRET = "sensitive-fixture-only";
    private static final String[] IDS = {
        "t17OptimisticLock", "t18RowLockAndRegistration", "t19LockTimeout", "t19Deadlock"
    };

    @ParameterizedTest
    @ValueSource(strings = {"NO_CONSOLE", "C06", "DEV", "ROOT", "MIGRATOR", "EXTERNAL_URL", "T08",
            "RUN_ID", "VERSION", "DATADIR", "UNAPPROVED"})
    void inputRefusalNeverObtainsADriverOrPassword(String variant) throws Exception {
        String[] args = switch (variant) {
            case "C06" -> new String[]{"--c06-t08-t16", ARGS[1]};
            case "DEV" -> new String[]{ARGS[0], "--target=dev"};
            case "ROOT" -> new String[]{ARGS[0], ARGS[1], "--user=root"};
            case "MIGRATOR" -> new String[]{ARGS[0], ARGS[1], "--user=jobridge_test_migrator"};
            case "EXTERNAL_URL" -> new String[]{ARGS[0], ARGS[1], "--url=jdbc:mariadb://example.invalid/test"};
            case "T08" -> new String[]{ARGS[0], ARGS[1], "--case=T08"};
            default -> ARGS;
        };
        var terminal = mock(C06DatabaseEntry.Terminal.class);
        when(terminal.line(anyString())).thenReturn(
                variant.equals("RUN_ID") ? "C06-FAKE" : RUN,
                variant.equals("VERSION") ? "10.11.19-MariaDB" : VERSION,
                variant.equals("DATADIR") ? "C:/wrong/" : DATADIR,
                variant.equals("UNAPPROVED") ? "YES" : C07DatabaseEntry.APPROVAL);
        var supplied = new AtomicBoolean();
        var evidence = new ArrayList<String>();
        assertFalse(entry(args, variant.equals("NO_CONSOLE") ? null : terminal,
                () -> { supplied.set(true); return null; }, evidence));
        assertFalse(supplied.get());
        verify(terminal, never()).password();
        assertEquals(1, evidence.size());
        assertTrue(evidence.getFirst().startsWith("C07_STATUS=FAIL"));
    }

    @Test
    void ordinaryAndOppositeEntryCasesRefuseBeforePhysicalConnect() throws Exception {
        var ordinary = new FoundationDatabaseIT();
        assertThrows(IllegalStateException.class, ordinary::requireApprovedEnvironment);
        Driver driver = mock(Driver.class);
        var c07 = scope(driver, new ArrayList<>(), pre(), true);
        var c06 = scope(driver, new ArrayList<>(), C06DatabaseEntry.CASES.getFirst(), false);
        try {
            var c07Trial = FoundationDatabaseIT.scoped(c07);
            for (var item : C06DatabaseEntry.CASES) {
                assertThrows(IllegalStateException.class, () -> item.trial().run(c07Trial));
            }
            var c06Trial = FoundationDatabaseIT.scoped(c06);
            for (var item : C07DatabaseEntry.CASES) {
                assertThrows(IllegalStateException.class, () -> item.trial().run(ordinary));
                assertThrows(IllegalStateException.class, () -> item.trial().run(c06Trial));
            }
            verifyNoInteractions(driver);
        } finally {
            finish(c07);
            finish(c06);
        }
    }

    @Test
    void schoolEntryRunsFixedFourTrialsThroughSchoolJdbcOnly() throws Exception {
        var fake = new FakeJdbc("SCHOOL");
        var terminal = mock(C06DatabaseEntry.Terminal.class);
        when(terminal.line(anyString())).thenReturn(RUN, DatabaseEnvironment.SCHOOL_VERSION,
                DatabaseEnvironment.SCHOOL_DATADIR, "APPROVE SCHOOL C07 T17-T19 TEST C06 RETAINED EXCLUSIVE");
        char[] password = SECRET.toCharArray();
        when(terminal.password()).thenReturn(password);
        var evidence = new ArrayList<String>();
        assertTrue(entry(new String[]{ARGS[0], ARGS[1], "--environment=school"}, terminal,
                () -> fake.driver, evidence), () -> String.join("\n", evidence));
        assertArrayEquals(new char[password.length], password);
        assertEquals(6, fake.commits.get());
        assertEquals(0, fake.live.get());
        verify(fake.driver, atLeastOnce()).connect(eq(DatabaseEnvironment.SCHOOL.url("test")), any(Properties.class));
        verify(fake.driver, never()).connect(eq(URL), any(Properties.class));
    }

    @Test
    void realGuardAndFixedFourTrialsRunThroughFakeJdbcWithSixCommits() throws Exception {
        var fake = new FakeJdbc("");
        var evidence = new ArrayList<String>();
        char[] password = SECRET.toCharArray();
        assertTrue(entry(ARGS, approved(password), () -> fake.driver, evidence), () -> String.join("\n", evidence));
        assertArrayEquals(new char[password.length], password);
        assertEquals(List.of(IDS), evidence.stream().filter(line -> line.contains(" START=") && line.contains("IMP01-"))
                .map(line -> line.split("CASE_ID=")[1].split(" ")[0]).toList());
        assertEquals(6, fake.commits.get());
        assertEquals(3, fake.maxLive.get());
        assertEquals(0, fake.live.get());
        assertEquals(13, fake.committedRows("users").size());
        assertEquals(6, fake.committedRows("staff").size());
        assertEquals(2, fake.committedRows("attendance").size());
        assertEquals(1, fake.committedRows("attendance_history").size());
        assertEquals(1, fake.t18Blocked.get());
        assertEquals(1, fake.t18Released.get());
        assertTrue(evidence.stream().anyMatch(line -> line.contains("PEER_INCOMPLETE_BEFORE_COMMIT_MS=100")));
        assertTrue(evidence.stream().anyMatch(line -> line.contains("PEER_ACTIVE=1")));
        assertEquals(2, evidence.stream().filter(line -> line.contains("EXPECTED_LOCK_REJECTION=PASS")).count());
        assertTrue(evidence.getLast().endsWith("C07_STATUS=PASS"));
        assertTrue(evidence.stream().noneMatch(line -> line.contains(SECRET)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TIMING", "TIMEOUT_STATE", "DEADLOCK_VENDOR", "WRONG_OPERATION", "UNEXPECTED_TYPE",
            "MUTATE_C06", "BAD_ROW", "INVALID_KEY", "PRIOR_CASE_KEY", "DUPLICATE_KEYS",
            "SESSION_TARGET", "SESSION_MODE", "COMMIT", "ROLLBACK", "CLOSE"})
    void unexpectedResultsStopWithoutLeakingContent(String fault) throws Exception {
        var fake = new FakeJdbc(fault);
        var output = new ArrayList<String>();
        char[] password = SECRET.toCharArray();
        assertFalse(entry(ARGS, approved(password), () -> fake.driver, output), () -> String.join("\n", output));
        assertArrayEquals(new char[password.length], password);
        assertTrue(output.stream().noneMatch(line -> line.contains(SECRET) || line.contains("SQLException")));
        assertTrue(output.stream().anyMatch(line -> line.contains("MANAGEMENT=POST") && line.endsWith("NOT_RUN")));
        boolean uncertain = List.of("COMMIT", "ROLLBACK", "CLOSE").contains(fault);
        assertTrue(output.getLast().endsWith("C07_STATUS=" + (uncertain ? "UNKNOWN" : "FAIL")),
                () -> String.join("\n", output));
        if (!fault.equals("CLOSE")) assertEquals(0, fake.live.get());
        if (List.of("INVALID_KEY", "DUPLICATE_KEYS", "COMMIT", "SESSION_TARGET", "SESSION_MODE").contains(fault)) {
            assertEquals(0, fake.commits.get());
        }
        if (fault.equals("MUTATE_C06")) {
            assertEquals(2, fake.commits.get());
            assertTrue(output.stream().anyMatch(line -> line.contains("CASE_ID=t18RowLockAndRegistration")
                    && line.endsWith("NOT_RUN")));
        }
        if (fault.equals("TIMEOUT_STATE") || fault.equals("WRONG_OPERATION")) {
            assertFalse(output.stream().anyMatch(line -> line.contains("EXPECTED_LOCK_REJECTION=PASS")));
            assertTrue(output.stream().anyMatch(line -> line.contains("CASE_ID=t19Deadlock") && line.endsWith("NOT_RUN")));
        }
        if (fault.equals("DEADLOCK_VENDOR")) {
            assertEquals(1, output.stream().filter(line -> line.contains("EXPECTED_LOCK_REJECTION=PASS")).count());
        }
    }

    @Test
    void refusesFourthPhysicalLoanAndSubsequentLending() throws Exception {
        var fake = new FakeJdbc("");
        var s = scope(fake.driver, new ArrayList<>(), pre(), true);
        try (Connection a = s.open(); Connection b = s.open(); Connection c = s.open()) {
            assertEquals(3, fake.live.get());
            assertThrows(SQLException.class, s::open);
            assertThrows(SQLException.class, s::open);
            assertEquals(3, fake.connects.get());
        } finally {
            finish(s);
        }
        assertEquals(0, fake.live.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"LOAN", "STATEMENT", "ROWS", "CLOSE", "ARBITRARY_WORKER", "LATE"})
    void accessIsThreadOwnedEvenDuringAnAdmittedCase(String action) throws Exception {
        var fake = new FakeJdbc("");
        var item = C07DatabaseEntry.CASES.getFirst();
        var s = scope(fake.driver, new ArrayList<>(), item, true);
        try {
            createFixture(s, item.id());
            try (Connection owner = s.open(); var statement = owner.prepareStatement("SELECT CONNECTION_ID()");
                    var rows = statement.executeQuery()) {
                if (action.equals("ARBITRARY_WORKER") || action.equals("LATE")) {
                    var task = new FutureTask<>(() -> assertThrows(SQLException.class, s::open));
                    if (action.equals("LATE")) s.c07Scope().join();
                    Thread.startVirtualThread(task);
                    task.get(5, TimeUnit.SECONDS);
                } else {
                    var task = s.c07Scope().submit(C07DatabaseEntry.Role.PEER, () -> {
                        assertThrows(SQLException.class, switch (action) {
                            case "LOAN" -> () -> owner.getTransactionIsolation();
                            case "STATEMENT" -> () -> statement.setQueryTimeout(5);
                            case "ROWS" -> rows::next;
                            case "CLOSE" -> owner::close;
                            default -> throw new AssertionError();
                        });
                        return null;
                    });
                    task.get(5, TimeUnit.SECONDS);
                }
                assertTrue(s.stopped());
                assertEquals(2, fake.connects.get());
            }
        } finally {
            finish(s);
        }
        assertEquals(0, fake.live.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DML", "LOCK", "SQL", "TYPE", "SAVEPOINT", "OWNER_COMMIT", "PEER_COMMIT", "ROLE"})
    void fixedPermissionAndCommitGuardStopsBeforeDisallowedOperation(String operation) throws Exception {
        var fake = new FakeJdbc("");
        var item = C07DatabaseEntry.CASES.get(operation.equals("LOCK") ? 1 : 0);
        var s = scope(fake.driver, new ArrayList<>(), item, true);
        try {
            createFixture(s, item.id());
            try (Connection owner = s.open()) {
                owner.setAutoCommit(false);
                switch (operation) {
                    case "DML" -> assertThrows(SQLException.class,
                            () -> changeVersion(owner, C07DatabaseEntry.OPTIMISTIC_UPDATE, 31L));
                    case "LOCK" -> assertThrows(SQLException.class, () -> {
                        try (var statement = owner.prepareStatement(C07DatabaseEntry.USER_LOCK)) {
                            statement.setObject(1, 35L);
                            statement.executeQuery();
                        }
                    });
                    case "SQL" -> assertThrows(SQLException.class,
                            () -> owner.prepareStatement("SELECT CONNECTION_ID(); SELECT 1"));
                    case "TYPE" -> assertThrows(SQLException.class,
                            () -> changeVersion(owner, C07DatabaseEntry.OPTIMISTIC_UPDATE, "101"));
                    case "SAVEPOINT" -> assertThrows(SQLException.class, owner::setSavepoint);
                    case "OWNER_COMMIT" -> assertThrows(SQLException.class, owner::commit);
                    case "PEER_COMMIT" -> s.c07Scope().submit(C07DatabaseEntry.Role.PEER, () -> {
                        try (Connection peer = s.open()) {
                            peer.setAutoCommit(false);
                            assertThrows(SQLException.class, peer::commit);
                            peer.rollback();
                        }
                        return null;
                    }).get(5, TimeUnit.SECONDS);
                    case "ROLE" -> assertThrows(SQLException.class,
                            () -> s.c07Scope().submit(C07DatabaseEntry.Role.DEADLOCK_A, () -> 0));
                    default -> throw new AssertionError();
                }
                owner.rollback();
            }
        } finally {
            finish(s);
        }
        assertTrue(s.stopped());
        assertEquals(1, fake.commits.get());
        assertEquals(0, fake.invalidMutationAttempts.get());
    }

    @Test
    void expectedLockFailureIsLoanLocalAndRequiresFullRollbackBeforeClosing() throws Exception {
        var fake = new FakeJdbc("");
        var output = new ArrayList<String>();
        var item = C07DatabaseEntry.CASES.get(2);
        var s = scope(fake.driver, output, item, true);
        try {
            createFixture(s, item.id());
            try (Connection owner = s.open()) {
                owner.setAutoCommit(false);
                lock(owner, 101L);
                s.c07Scope().submit(C07DatabaseEntry.Role.PEER, () -> {
                    try (Connection peer = s.open()) {
                        peer.setAutoCommit(false);
                        assertEquals(1, changeVersion(peer, C07DatabaseEntry.LOCK_UPDATE, 102L));
                        var rejection = assertThrows(SQLException.class, () -> lock(peer, 101L));
                        assertEquals(1205, rejection.getErrorCode());
                        assertEquals("HY000", rejection.getSQLState());
                        assertFalse(s.stopped());
                        peer.rollback();
                        assertThrows(SQLException.class, () -> peer.prepareStatement("SELECT CONNECTION_ID()"));
                    }
                    return null;
                }).get(5, TimeUnit.SECONDS);
                owner.rollback();
            }
        } finally {
            finish(s);
        }
        assertEquals(1, output.stream().filter(line -> line.contains("EXPECTED_LOCK_REJECTION=PASS")).count());
        assertEquals(0, fake.live.get());
    }

    @Test
    void entryLinkageFailureUsesFixedClassification() throws Exception {
        var output = new ArrayList<String>();
        assertFalse(entry(ARGS, approved(SECRET.toCharArray()), () -> { throw new NoClassDefFoundError(SECRET); }, output));
        assertEquals(List.of("C07_STATUS=FAIL REASON=C07_ENTRY_LINKAGE"), output);
    }

    @Test
    void confirmedCancellationAfterFailureDoesNotTurnKnownFailureIntoUnknown() throws Exception {
        var fake = new FakeJdbc("");
        var item = C07DatabaseEntry.CASES.getFirst();
        var s = scope(fake.driver, new ArrayList<>(), item, true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            createFixture(s, item.id());
            var gate = s.c07Scope();
            gate.submit(C07DatabaseEntry.Role.PEER, () -> {
                try (Connection peer = s.open()) {
                    peer.setAutoCommit(false);
                    entered.countDown();
                    try {
                        release.await();
                    } finally {
                        peer.rollback();
                    }
                }
                return null;
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            s.stop(false);
            gate.join();
            assertEquals("FAIL", s.verdict());
            assertEquals(0, fake.live.get());
        } finally {
            release.countDown();
            finish(s);
        }
    }

    @Test
    void unconfirmedWorkerTerminationIsUnknownAndAdmissionStaysClosed() throws Exception {
        var fake = new FakeJdbc("");
        var item = C07DatabaseEntry.CASES.getFirst();
        var s = scope(fake.driver, new ArrayList<>(), item, true);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            createFixture(s, item.id());
            var gate = s.c07Scope();
            var worker = gate.submit(C07DatabaseEntry.Role.PEER, () -> {
                entered.countDown();
                while (release.getCount() != 0) {
                    try { release.await(); } catch (InterruptedException ignored) { }
                }
                assertThrows(SQLException.class, s::open);
                return null;
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertThrows(SQLException.class, gate::join);
            assertEquals("UNKNOWN", s.verdict());
            assertThrows(SQLException.class, s::open);
            release.countDown();
            worker.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            finish(s);
        }
        assertEquals(1, fake.connects.get());
    }

    @Test
    void t18RequiresAnIncompletePeerBeforeWinnerCommit() throws Exception {
        assertThrows(AssertionError.class, () -> FoundationDatabaseIT.observeIncomplete(CompletableFuture.completedFuture(0)));
        assertDoesNotThrow(() -> FoundationDatabaseIT.observeIncomplete(new CompletableFuture<>()));
    }

    private static C06DatabaseEntry.Case pre() {
        return new C06DatabaseEntry.Case("PRE", "c06_retained_baseline", ignored -> { });
    }

    private static C06DatabaseEntry.Session scope(Driver driver, List<String> lines,
            C06DatabaseEntry.Case item, boolean c07) throws Exception {
        var ctor = C06DatabaseEntry.Session.class.getDeclaredConstructor(
                Driver.class, char[].class, String.class, Consumer.class, boolean.class);
        ctor.setAccessible(true);
        var session = ctor.newInstance(driver, SECRET.toCharArray(), RUN, (Consumer<String>) lines::add, c07);
        var start = C06DatabaseEntry.Session.class.getDeclaredMethod("start", C06DatabaseEntry.Case.class);
        start.setAccessible(true);
        start.invoke(session, item);
        return session;
    }

    private static void finish(C06DatabaseEntry.Session session) throws Exception {
        var finish = C06DatabaseEntry.Session.class.getDeclaredMethod("finish");
        finish.setAccessible(true);
        finish.invoke(session);
    }

    private static void createFixture(C06DatabaseEntry.Session s, String caseId) throws Exception {
        var fixture = FoundationDatabaseIT.class.getDeclaredMethod("fixture", boolean.class, String.class);
        fixture.setAccessible(true);
        fixture.invoke(FoundationDatabaseIT.scoped(s), false, caseId);
    }

    private static boolean entry(String[] args, C06DatabaseEntry.Terminal terminal, Supplier<Driver> driver,
            List<String> evidence) throws Exception {
        Method method = C06DatabaseEntry.class.getDeclaredMethod("entry", String[].class, C06DatabaseEntry.Terminal.class,
                Supplier.class, Consumer.class, boolean.class);
        method.setAccessible(true);
        return (boolean) method.invoke(null, args, terminal, driver, (Consumer<String>) evidence::add, true);
    }

    private static C06DatabaseEntry.Terminal approved(char[] password) {
        var terminal = mock(C06DatabaseEntry.Terminal.class);
        when(terminal.line(anyString())).thenReturn(RUN, VERSION, DATADIR, C07DatabaseEntry.APPROVAL);
        when(terminal.password()).thenReturn(password);
        return terminal;
    }

    private static int changeVersion(Connection c, String sql, Object id) throws SQLException {
        try (var statement = c.prepareStatement(sql)) {
            statement.setObject(1, id);
            return statement.executeUpdate();
        }
    }

    private static void lock(Connection c, long id) throws SQLException {
        try (var statement = c.prepareStatement(C07DatabaseEntry.USER_LOCK)) {
            statement.setObject(1, id);
            try (var rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(id, rows.getLong(1));
            }
        }
    }

    /** Deterministic in-memory JDBC double. It releases simulated locks only at transaction boundaries. */
    private static final class FakeJdbc {
        final Driver driver = mock(Driver.class);
        final AtomicInteger live = new AtomicInteger();
        final AtomicInteger maxLive = new AtomicInteger();
        final AtomicInteger connects = new AtomicInteger();
        final AtomicInteger commits = new AtomicInteger();
        final AtomicInteger invalidMutationAttempts = new AtomicInteger();
        final AtomicInteger t18Blocked = new AtomicInteger();
        final AtomicInteger t18Released = new AtomicInteger();
        private final AtomicLong keys = new AtomicLong(100);
        private final Map<String, Map<Long, Map<String, String>>> committed = new HashMap<>();
        private final Map<Long, Transaction> locks = new ConcurrentHashMap<>();
        private final String fault;

        FakeJdbc(String fault) throws SQLException {
            this.fault = fault;
            for (long id : List.of(31L, 32L, 33L, 34L, 35L)) retained("users", id);
            for (long id : List.of(28L, 29L)) retained("staff", id);
            retained("attendance", 34L);
            when(driver.connect(anyString(), any(Properties.class))).thenAnswer(call -> {
                assertEquals("SCHOOL".equals(fault) ? DatabaseEnvironment.SCHOOL.url("test") : URL, call.getArgument(0));
                Properties props = call.getArgument(1);
                assertEquals("jobridge_test_app", props.getProperty("user"));
                assertEquals("3000", props.getProperty("connectTimeout"));
                assertEquals("10000", props.getProperty("socketTimeout"));
                int count = live.incrementAndGet();
                maxLive.accumulateAndGet(count, Math::max);
                return new Transaction(connects.incrementAndGet()).raw();
            });
        }

        private void retained(String table, long id) {
            committed.computeIfAbsent(table, ignored -> new LinkedHashMap<>()).put(id,
                    new HashMap<>(Map.of("id", Long.toString(id), "name", "retained-" + id)));
        }

        synchronized Map<Long, Map<String, String>> committedRows(String table) {
            return new LinkedHashMap<>(committed.getOrDefault(table, Map.of()));
        }

        private final class Transaction {
            private final int number;
            private final Map<String, Map<Long, Map<String, String>>> pending = new HashMap<>();
            private final AtomicBoolean auto = new AtomicBoolean(true);
            private final AtomicBoolean closed = new AtomicBoolean();
            private volatile CountDownLatch boundary = new CountDownLatch(1);
            private long updated;

            Transaction(int number) { this.number = number; }

            Connection raw() throws SQLException {
                var f = new DatabaseSessionValidatorTests.Fixture();
                var cursor = new AtomicBoolean();
                when(f.rows.next()).thenAnswer(call -> {
                    boolean previous = cursor.get();
                    cursor.set(!previous);
                    return !previous;
                });
                boolean school = "SCHOOL".equals(fault);
                when(f.rows.getString(1)).thenReturn(school ? DatabaseEnvironment.SCHOOL_VERSION : VERSION);
                if (school) when(f.rows.getString(2)).thenReturn("3306");
                when(f.rows.getString(3)).thenReturn("jobridge_attendance_test");
                when(f.rows.getString(4)).thenReturn(fault.equals("SESSION_TARGET") ? "root@localhost" : "jobridge_test_app@localhost");
                when(f.rows.getString(5)).thenReturn(school ? DatabaseEnvironment.SCHOOL_DATADIR : DATADIR);
                if (fault.equals("SESSION_MODE")) when(f.rows.getString(16)).thenReturn("0");
                when(f.rows.getString(15)).thenAnswer(call -> auto.get() ? "1" : "0");
                when(f.connection.getAutoCommit()).thenAnswer(call -> auto.get());
                when(f.connection.isClosed()).thenAnswer(call -> closed.get());
                doAnswer(call -> { auto.set(call.getArgument(0)); return null; }).when(f.connection).setAutoCommit(anyBoolean());
                doAnswer(call -> prepare(call.getArgument(0))).when(f.connection).prepareStatement(anyString());
                doAnswer(call -> prepare(call.getArgument(0))).when(f.connection)
                        .prepareStatement(anyString(), eq(Statement.RETURN_GENERATED_KEYS));
                doAnswer(call -> { commit(); return null; }).when(f.connection).commit();
                doAnswer(call -> { rollback(); return null; }).when(f.connection).rollback();
                doAnswer(call -> {
                    if (fault.equals("CLOSE") && number == 1) throw new SQLException(SECRET);
                    assertTrue(pending.isEmpty(), "no unconfirmed fake changes at close");
                    assertTrue(closed.compareAndSet(false, true), "no double close");
                    live.decrementAndGet();
                    release();
                    return null;
                }).when(f.connection).close();
                return f.connection;
            }

            private void commit() throws SQLException {
                if (fault.equals("COMMIT")) throw new SQLException(SECRET);
                synchronized (FakeJdbc.this) {
                    pending.forEach((table, rows) -> committed.computeIfAbsent(table, ignored -> new LinkedHashMap<>()).putAll(rows));
                    if (commits.incrementAndGet() == 2 && fault.equals("MUTATE_C06")) {
                        committed.get("users").get(31L).put("name", "changed-fake-row");
                    }
                }
                pending.clear();
                release();
            }

            private void rollback() throws SQLException {
                // The double releases changes even for a broken reply so the test observes uncertain completion.
                pending.clear();
                release();
                if (fault.equals("ROLLBACK") && number == 3) throw new SQLException(SECRET);
            }

            private void release() {
                locks.entrySet().removeIf(entry -> entry.getValue() == this);
                boundary.countDown();
                boundary = new CountDownLatch(1);
            }

            private Map<Long, Map<String, String>> rows(String table) {
                var view = committedRows(table);
                view.putAll(pending.getOrDefault(table, Map.of()));
                return view;
            }

            private PreparedStatement prepare(String sql) throws SQLException {
                var statement = mock(PreparedStatement.class);
                var parameters = new HashMap<Integer, Object>();
                var key = new AtomicLong();
                doAnswer(call -> {
                    parameters.put(call.getArgument(0), call.getArgument(1));
                    return null;
                }).when(statement).setObject(anyInt(), any());
                when(statement.executeUpdate()).thenAnswer(call -> {
                    if (sql.startsWith("INSERT INTO")) {
                        key.set(insert(sql, parameters));
                        return 1;
                    }
                    return update(sql, parameters);
                });
                when(statement.getGeneratedKeys()).thenAnswer(call -> fault.equals("DUPLICATE_KEYS")
                        ? result(1, List.of(List.of("101"), List.of("102"))) : scalar(key.get()));
                when(statement.executeQuery()).thenAnswer(call -> query(sql, parameters));
                return statement;
            }

            private long insert(String sql, Map<Integer, Object> parameters) {
                String table = quotedTable(sql, "INSERT INTO `");
                String[] columns = sql.substring(sql.indexOf('(') + 1, sql.indexOf(')')).replace("`", "").split(",");
                long id = keys.incrementAndGet();
                var row = new HashMap<String, String>();
                row.put("id", Long.toString(id));
                for (int index = 0; index < columns.length; index++) {
                    assertNotNull(parameters.get(index + 1));
                    row.put(columns[index], parameters.get(index + 1).toString());
                }
                if (List.of("users", "staff", "attendance").contains(table)) row.put("version", "1");
                if (table.equals("staff")) {
                    row.put("must_change_password", "1");
                    row.put("failed_login_count", "0");
                    row.put("auth_version", "1");
                }
                if (table.equals("attendance")) {
                    row.put("is_deleted", "0");
                    row.put("active_slot", "1");
                }
                pending.computeIfAbsent(table, ignored -> new LinkedHashMap<>()).put(id, row);
                if (fault.equals("INVALID_KEY")) return 31L;
                if (fault.equals("PRIOR_CASE_KEY") && id == 104L) return 101L;
                return id;
            }

            private int update(String sql, Map<Integer, Object> params) throws SQLException {
                long id = ((Number) params.get(1)).longValue();
                if (!sql.equals(C07DatabaseEntry.OPTIMISTIC_UPDATE) && !sql.equals(C07DatabaseEntry.LOCK_UPDATE)
                        || id <= 100L) {
                    invalidMutationAttempts.incrementAndGet();
                    throw new AssertionError("fake saw prohibited update");
                }
                var old = rows("users").get(id);
                if (fault.equals("WRONG_OPERATION") && old.get("name").contains(IDS[2])) throw rejection("HY000", 1205);
                if (fault.equals("UNEXPECTED_TYPE")) throw new IllegalStateException(SECRET);
                int version = Integer.parseInt(old.get("version"));
                if (sql.equals(C07DatabaseEntry.OPTIMISTIC_UPDATE) && version != 1) return 0;
                assertNull(locks.putIfAbsent(id, this), "fake update targets distinct rows until winner commits");
                var updatedRow = new HashMap<>(old);
                updatedRow.put("version", Integer.toString(version + 1));
                if (fault.equals("BAD_ROW")) updatedRow.put("status", "SUSPENDED");
                pending.computeIfAbsent("users", ignored -> new LinkedHashMap<>()).put(id, updatedRow);
                updated = id;
                return 1;
            }

            private ResultSet query(String sql, Map<Integer, Object> params) throws Exception {
                return switch (sql) {
                    case "SELECT CONNECTION_ID()" -> scalar(number);
                    case "SELECT @@session.innodb_lock_wait_timeout" -> scalar(2);
                    case C07DatabaseEntry.VERSION -> scalar(Integer.parseInt(rows("users")
                            .get(((Number) params.get(1)).longValue()).get("version")));
                    case C07DatabaseEntry.USER_LOCK -> lockRow(((Number) params.get(1)).longValue());
                    case C07DatabaseEntry.ACTIVE_ATTENDANCE -> scalar(rows("attendance").values().stream()
                            .filter(row -> params.get(1).toString().equals(row.get("user_id"))
                                    && params.get(2).equals(row.get("attendance_date"))
                                    && "1".equals(row.get("active_slot"))).count());
                    case C07DatabaseEntry.CREATE_HISTORY -> scalar(rows("attendance_history").values().stream()
                            .filter(row -> params.get(1).toString().equals(row.get("attendance_id"))
                                    && "CREATE".equals(row.get("operation_type"))).count());
                    default -> snapshot(sql);
                };
            }

            private ResultSet lockRow(long id) throws Exception {
                if (id <= 100L) {
                    invalidMutationAttempts.incrementAndGet();
                    throw new AssertionError("fake saw prohibited lock");
                }
                Transaction held = locks.putIfAbsent(id, this);
                if (held == null || held == this) return scalar(id);
                String label = rows("users").get(id).get("name");
                if (label.contains(IDS[2])) throw rejection(fault.equals("TIMEOUT_STATE") ? "40001" : "HY000", 1205);
                if (label.contains(IDS[3]) && updated > id) {
                    throw fault.equals("DEADLOCK_VENDOR") ? rejection("HY000", 1205) : rejection("40001", 1213);
                }
                if (label.contains(IDS[1])) {
                    if (fault.equals("TIMING")) return scalar(id);
                    t18Blocked.incrementAndGet();
                }
                CountDownLatch end = held.boundary;
                if (locks.get(id) == held) assertTrue(end.await(5, TimeUnit.SECONDS), "fake waiting connection released");
                assertNull(locks.putIfAbsent(id, this), "fake lock now available");
                if (label.contains(IDS[1])) t18Released.incrementAndGet();
                return scalar(id);
            }

            private ResultSet snapshot(String sql) {
                if (sql.startsWith("SELECT COUNT(*) FROM `")) return scalar(rows(quotedTable(sql, " FROM `")).size());
                assertTrue(sql.startsWith("SELECT `") && sql.contains(" ORDER BY "), "unexpected fake query");
                var columns = sql.substring(7, sql.indexOf(" FROM ")).replace("`", "").split(",");
                var rows = rows(quotedTable(sql, " FROM `")).entrySet().stream().sorted(Map.Entry.comparingByKey())
                        .map(entry -> Arrays.stream(columns).map(entry.getValue()::get).toList()).toList();
                return result(columns.length, rows);
            }
        }

        private static String quotedTable(String sql, String marker) {
            int begin = sql.indexOf(marker) + marker.length();
            return sql.substring(begin, sql.indexOf('`', begin));
        }

        private static SQLException rejection(String state, int vendor) { return new SQLException(SECRET, state, vendor); }

        private static ResultSet scalar(long value) { return result(1, List.of(List.of(Long.toString(value)))); }

        private static ResultSet result(int columns, List<List<String>> data) {
            var metadata = mock(ResultSetMetaData.class);
            try {
                when(metadata.getColumnCount()).thenReturn(columns);
            } catch (SQLException failure) {
                throw new AssertionError(failure);
            }
            var row = new AtomicInteger(-1);
            var wasNull = new AtomicBoolean();
            return (ResultSet) Proxy.newProxyInstance(ResultSet.class.getClassLoader(), new Class<?>[]{ResultSet.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "next" -> row.incrementAndGet() < data.size();
                        case "getMetaData" -> metadata;
                        case "getString", "getLong" -> {
                            String value = data.get(row.get()).get((Integer) args[0] - 1);
                            wasNull.set(value == null);
                            yield method.getName().equals("getString") ? value : value == null ? 0L : Long.parseLong(value);
                        }
                        case "wasNull" -> wasNull.get();
                        case "close" -> null;
                        default -> throw new AssertionError(method.getName());
                    });
        }
    }
}
