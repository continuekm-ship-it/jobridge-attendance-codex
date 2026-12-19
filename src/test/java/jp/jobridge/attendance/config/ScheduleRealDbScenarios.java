package jp.jobridge.attendance.config;

import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.ScheduleRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ScheduleChangePolicy;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;

/** QR-IMPL11 real-DB scenarios for ScheduleJdbcRepository (fictional users only, dedicated schema, nothing secret printed).
 * Every statement and bound parameter is checked against the schedule SQL catalog. Attendance must never change. */
final class ScheduleRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final StaffPrincipal gone = new StaffPrincipal(3, StaffRole.STAFF, 1, false);
    private final ScheduleChangePolicy policy = new ScheduleChangePolicy();
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    ScheduleRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        ScheduleJdbcSql.templates().forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    private String digest() throws SQLException {
        return text("SELECT CONCAT_WS('/',(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,user_id,effective_from_date,COALESCE(start_time,''),COALESCE(end_time,''),version) ORDER BY id)),'') FROM user_schedules),"
                + "(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,user_id,schedule_date,COALESCE(start_time,''),COALESCE(end_time,''),version) ORDER BY id)),'') FROM daily_schedules),(SELECT COUNT(*) FROM operation_logs))");
    }
    private String attendanceDigest() throws SQLException {
        return text("SELECT CONCAT_WS('/',COUNT(*),COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,user_id,attendance_date,attendance_type,schedule_source,COALESCE(scheduled_start_time,''),COALESCE(scheduled_end_time,''),is_deleted,version,updated_at_epoch_ms) ORDER BY id)),'')) FROM attendance");
    }
    private void pass(String id, String what) { ev.accept(id + " PASS " + what); }

    private Connection checked(Connection real) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (p, m, a) -> {
            try {
                if (m.getName().equals("prepareStatement") && a.length == 1) {
                    String sql = (String) a[0];
                    List<Object> rules = catalog.get(sql);
                    if (rules == null) { violations.add("NOT_IN_CATALOG"); throw new SQLException("NOT_IN_CATALOG"); }
                    PreparedStatement ps = real.prepareStatement(sql);
                    return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(), new Class<?>[] {PreparedStatement.class}, (pp, mm, aa) -> {
                        try {
                            if (mm.getName().startsWith("set") && aa != null && aa.length == 2 && aa[0] instanceof Integer i && !mm.getName().equals("setQueryTimeout")) {
                                if (i > rules.size()) violations.add("EXTRA_PARAM");
                                else { var r = (ApprovedJdbcOperations.Parameter) rules.get(i - 1);
                                    if (!(r.setter().equals(mm.getName()) && r.type().isInstance(aa[1]) && r.condition().test(aa[1]))) violations.add("RULE_REJECT"); }
                            }
                            return mm.invoke(ps, aa);
                        } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                    });
                }
                return m.invoke(real, a);
            } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
        });
    }
    private ScheduleJdbcRepository repo(Clock clock) throws Exception {
        var s = mock(ValidatingDataSource.class);
        when(s.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenAnswer(inv -> {
            Function<Connection, Object> work = inv.getArgument(1);
            try (Connection c = db.app()) {
                c.setAutoCommit(false);
                c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                try { Object r = work.apply(checked(c)); c.commit(); return r; }
                catch (RuntimeException e) { c.rollback(); e.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of())); throw e; }
            }
        });
        return new ScheduleJdbcRepository(s, clock);
    }

    private long uActive, uGrad;
    private LocalDate today, future;
    private void user(String name, String status, LocalDate start, long ms, boolean grad) throws SQLException {
        exec("INSERT INTO users (name,enrollment_start_date,status,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ('" + name + "','" + start + "','" + status + "',1," + ms + "," + ms + ")");
        long id = scalar("SELECT MAX(id) FROM users");
        exec("INSERT INTO user_status_history (user_id,effective_from_date,status,enrollment_start_date,recorded_by_staff_id,recorded_at_epoch_ms) VALUES (" + id + ",'" + start + "','" + status + "','" + start + "',1," + ms + ")");
        if (grad) uGrad = id; else uActive = id;
    }
    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM users") == 0 && scalar("SELECT COUNT(*) FROM staff") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        long now = System.currentTimeMillis() - 60_000;
        today = LocalDate.now(JST); future = today.plusDays(7);
        String h = "{noop}x";
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('s-admin','S Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('s-staffer','S Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + "),"
                + "('s-gone','S Gone','" + h + "','STAFF',0,0,0,1,1," + now + "," + now + ")");
        user("予定架空一", "ACTIVE", today.minusDays(30), now, false);
        user("予定架空二", "GRADUATED", today.minusDays(30), now, true);
        // attendance fixtures inside the future range: one active, one deleted (never modified by schedule changes)
        long sec = now / 1000;
        exec("INSERT INTO attendance (user_id,attendance_date,attendance_type,schedule_source,actual_start_at_epoch_s,start_method,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ("
                + uActive + ",'" + future.plusDays(1) + "','ONSITE','UNSET'," + sec + ",'MANUAL',1," + now + "," + now + ")");
        exec("INSERT INTO attendance (user_id,attendance_date,attendance_type,schedule_source,actual_start_at_epoch_s,start_method,is_deleted,deleted_at_epoch_ms,deleted_by_staff_id,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ("
                + uActive + ",'" + future.plusDays(1) + "','ONSITE','UNSET'," + sec + ",'MANUAL',1," + now + ",1,1," + now + "," + now + ")");
        ev.accept("FIXTURE PASS staff=3, users=2 (ACTIVE, GRADUATED), attendance=2 (1 active, 1 deleted)");
    }

    private static Status map(ScheduleChangePolicy.Result r) {
        return switch (r) {
            case DENIED -> Status.DENIED; case INVALID_INPUT -> Status.INVALID_INPUT; case NOT_FOUND -> Status.NOT_FOUND;
            case DATE_CONFLICT, VERSION_CONFLICT, DATE_IMMUTABLE -> Status.CONFLICT; case PAST_DATE -> Status.PAST_DATE;
            case OUTSIDE_ENROLLMENT -> Status.OUTSIDE_ENROLLMENT; case READ_ONLY -> Status.READ_ONLY;
            case COPY_UNAVAILABLE, COPY_CHANGED -> Status.COPY_UNAVAILABLE; case CLOCK_REGRESSION -> Status.CLOCK_REGRESSION;
            case VERSION_OVERFLOW -> Status.VERSION_OVERFLOW; default -> Status.INCONSISTENT_STATE;
        };
    }
    private ScheduleRepository.WriteResult run(ScheduleJdbcRepository r, StaffPrincipal who, Command cmd, String address, AtomicInteger calls) {
        return r.change(who, cmd, Instant.now(), address, (snap, t) -> {
            if (calls != null) calls.incrementAndGet();
            var p = policy.plan(who, cmd, snap, t);
            return p.planned() ? new ScheduleRepository.Gate(Status.READY, p) : ScheduleRepository.Gate.reject(map(p.result()));
        });
    }
    private static Command base(long user, long id, long ver, LocalDate d, LocalTime s, LocalTime e) { return new Command(Kind.BASE, user, id, ver, d, new Times(s, e), CopyMode.NONE); }
    private static Command daily(long user, long id, long ver, LocalDate d, LocalTime s, LocalTime e) { return new Command(Kind.DAILY, user, id, ver, d, new Times(s, e), CopyMode.NONE); }

    void runAll() throws Exception {
        Clock clock = Clock.systemUTC();
        var repo = repo(clock);
        LocalTime t9 = LocalTime.of(9, 0), t17 = LocalTime.of(17, 0), t10 = LocalTime.of(10, 30);
        String attBefore = attendanceDigest();

        // S1 create: all nullable-time variants, base and daily
        var b1 = run(repo, admin, base(uActive, 0, 0, future, t9, t17), "127.0.0.1", null);
        var b2 = run(repo, admin, base(uActive, 0, 0, future.plusDays(10), t9, null), null, null);
        var b3 = run(repo, admin, base(uActive, 0, 0, future.plusDays(20), null, t17), null, null);
        var b4 = run(repo, admin, base(uActive, 0, 0, future.plusDays(30), null, null), null, null);
        var d1 = run(repo, admin, daily(uActive, 0, 0, future.plusDays(1), t10, t17), null, null);
        check(List.of(b1, b2, b3, b4, d1).stream().allMatch(w -> w.status() == Status.CREATED && w.version() == 1L), "S1 create " + b1 + b2 + b3 + b4 + d1);
        check(scalar("SELECT COUNT(*) FROM user_schedules") == 4 && scalar("SELECT COUNT(*) FROM daily_schedules") == 1
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type='SCHEDULE_CREATE' AND target_type='SCHEDULE'") == 5
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE source_address='127.0.0.1'") == 1, "S1 rows/audit");
        pass("S1", "create base x4 time variants + daily: rows and success audit (with before/after details)");

        // S2 read snapshot is complete and includes deleted attendance
        var rd = repo.read(admin, uActive, Instant.now());
        check(rd.status() == Status.READY && rd.snapshot().bases().size() == 4 && rd.snapshot().dailies().size() == 1
                && rd.snapshot().attendance().size() == 2 && rd.snapshot().attendance().stream().anyMatch(a -> a.deleted()) && rd.snapshot().latest() != null, "S2 read " + rd);
        check(repo.read(admin, 99999, Instant.now()).status() == Status.NOT_FOUND, "S2 not found");
        pass("S2", "read returns the whole user/history/schedules/attendance(incl. deleted) snapshot; unknown user is NOT_FOUND");

        // S3 update + unchanged
        long baseId = scalar("SELECT id FROM user_schedules WHERE effective_from_date='" + future + "'");
        var u1 = run(repo, admin, base(uActive, baseId, 1, future, t10, t17), null, null);
        check(u1.status() == Status.UPDATED && u1.version() == 2L && scalar("SELECT version FROM user_schedules WHERE id=" + baseId) == 2
                && text("SELECT start_time FROM user_schedules WHERE id=" + baseId).startsWith("10:30"), "S3 update " + u1);
        check(text("SELECT details FROM operation_logs WHERE operation_type='SCHEDULE_UPDATE'").contains("before=09:00/17:00 after=10:30/17:00"), "S3 audit details");
        long logs = scalar("SELECT COUNT(*) FROM operation_logs"); String before = digest();
        var same = run(repo, admin, base(uActive, baseId, 2, future, t10, t17), null, null);
        check(same.status() == Status.UNCHANGED && scalar("SELECT COUNT(*) FROM operation_logs") == logs + 1 && scalar("SELECT version FROM user_schedules WHERE id=" + baseId) == 2, "S3 unchanged " + same);
        pass("S3", "update bumps version and stores before/after; unchanged writes only an audit row");

        // S4 refusals write nothing
        before = digest();
        check(run(repo, admin, base(uActive, 0, 0, future, t9, t17), null, null).status() == Status.CONFLICT, "S4 duplicate date");
        check(run(repo, admin, base(uActive, baseId, 1, future, t9, t17), null, null).status() == Status.CONFLICT, "S4 stale version");
        check(run(repo, admin, base(uActive, 0, 0, today.minusDays(1), t9, t17), null, null).status() == Status.PAST_DATE, "S4 past date");
        check(run(repo, admin, base(uGrad, 0, 0, future, t9, t17), null, null).status() == Status.READ_ONLY, "S4 graduated user read-only");
        check(run(repo, admin, base(99999, 0, 0, future, t9, t17), null, null).status() == Status.NOT_FOUND, "S4 unknown user");
        check(before.equals(digest()), "S4 no write");
        pass("S4", "duplicate date, stale version, past date, graduated user, unknown user: refused with no write");

        // S5 authorization re-checked against the stored staff row
        before = digest();
        check(run(repo, gone, base(uActive, 0, 0, future.plusDays(40), t9, t17), null, null).status() == Status.DENIED, "S5 inactive staff");
        check(repo.read(gone, uActive, Instant.now()).status() == Status.DENIED, "S5 read denied");
        check(before.equals(digest()), "S5 no write");
        pass("S5", "inactive staff is denied for read and write");

        // S6 guard: called exactly once, a refusal leaves nothing behind
        var calls = new AtomicInteger();
        run(repo, admin, base(uActive, 0, 0, future.plusDays(50), t9, t17), null, calls);
        check(calls.get() == 1, "S6 guard calls " + calls.get());
        before = digest();
        var refused = repo.change(admin, base(uActive, 0, 0, future.plusDays(60), t9, t17), Instant.now(), null, (s, t) -> ScheduleRepository.Gate.reject(Status.RECONFIRM_REQUIRED));
        check(refused.status() == Status.RECONFIRM_REQUIRED && before.equals(digest()), "S6 refusal " + refused);
        pass("S6", "the guard runs exactly once under the locks; its refusal writes nothing");

        // S7 attendance never changes
        check(attBefore.equals(attendanceDigest()), "S7 attendance changed");
        pass("S7", "attendance (including the deleted row) is byte-identical after every schedule change");

        // S8 concurrency
        long dailyId = scalar("SELECT id FROM daily_schedules WHERE schedule_date='" + future.plusDays(1) + "'");
        var pool = Executors.newFixedThreadPool(2); var gate = new CountDownLatch(1); var fs = new ArrayList<Future<ScheduleRepository.WriteResult>>();
        for (LocalTime t : List.of(LocalTime.of(11, 0), LocalTime.of(12, 0))) fs.add(pool.submit(() -> { gate.await(); return run(repo(clock), admin, daily(uActive, dailyId, 1, future.plusDays(1), t, t17), null, null); }));
        gate.countDown();
        var st = new ArrayList<Status>(); for (var f : fs) st.add(f.get(30, TimeUnit.SECONDS).status());
        pool.shutdown(); Collections.sort(st);
        check(st.equals(List.of(Status.CONFLICT, Status.UPDATED).stream().sorted().toList()) && scalar("SELECT version FROM daily_schedules WHERE id=" + dailyId) == 2, "S8 " + st);
        pass("S8", "concurrent same-version updates: exactly one wins, one CONFLICT");

        // S9 audit failure rolls the whole change back
        before = digest();
        exec("CREATE TRIGGER trg_s9 BEFORE INSERT ON operation_logs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='s9'");
        var failed = run(repo, admin, base(uActive, 0, 0, future.plusDays(70), t9, t17), null, null);
        exec("DROP TRIGGER trg_s9");
        check(failed.status() == Status.ROLLED_BACK && before.equals(digest()), "S9 rollback " + failed);
        pass("S9", "an audit-write failure rolls back the schedule row (ROLLED_BACK)");

        check(attBefore.equals(attendanceDigest()), "attendance changed at end");
        check(violations.isEmpty(), "CATALOG " + violations);
        ev.accept("CATALOG PASS no statement outside the approved schedule catalog, no parameter rule violations");
    }
}
