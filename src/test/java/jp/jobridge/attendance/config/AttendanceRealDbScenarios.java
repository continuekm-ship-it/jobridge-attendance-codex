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
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AttendanceRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceChangePolicy;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;
import jp.jobridge.attendance.service.AttendanceInputPolicy.EditMode;
import jp.jobridge.attendance.service.AttendanceInputPolicy.TimeEdit;

/** QR-IMPL12 real-DB scenarios for AttendanceJdbcRepository (fictional users only, dedicated schema, nothing secret printed).
 * Every statement and bound parameter is checked against the attendance SQL catalog. */
final class AttendanceRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final StaffPrincipal staffer = new StaffPrincipal(2, StaffRole.STAFF, 1, false);
    private final StaffPrincipal gone = new StaffPrincipal(3, StaffRole.STAFF, 1, false);
    private final AttendanceChangePolicy policy = new AttendanceChangePolicy();
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private long u1, u2;

    AttendanceRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        AttendanceJdbcSql.templates().forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    private String digest() throws SQLException {
        return text("SELECT CONCAT_WS('/',(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,user_id,attendance_date,attendance_type,COALESCE(scheduled_start_time,''),COALESCE(scheduled_end_time,''),schedule_source,"
                + "COALESCE(actual_start_at_epoch_s,''),COALESCE(actual_end_at_epoch_s,''),COALESCE(contact_status,''),COALESCE(start_method,''),COALESCE(end_method,''),COALESCE(note,''),is_deleted,version,updated_at_epoch_ms) ORDER BY id)),'') FROM attendance),"
                + "(SELECT COUNT(*) FROM attendance_history),(SELECT COUNT(*) FROM operation_logs))");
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
    private AttendanceJdbcRepository repo(Clock clock) throws Exception {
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
        return new AttendanceJdbcRepository(s, clock);
    }

    private void user(String name, long ms, LocalDate start) throws SQLException {
        exec("INSERT INTO users (name,enrollment_start_date,status,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ('" + name + "','" + start + "','ACTIVE',1," + ms + "," + ms + ")");
        long id = scalar("SELECT MAX(id) FROM users");
        exec("INSERT INTO user_status_history (user_id,effective_from_date,status,enrollment_start_date,recorded_by_staff_id,recorded_at_epoch_ms) VALUES (" + id + ",'" + start + "','ACTIVE','" + start + "',1," + ms + ")");
        if (u1 == 0) u1 = id; else u2 = id;
    }
    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM users") == 0 && scalar("SELECT COUNT(*) FROM staff") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        long now = System.currentTimeMillis() - 3_600_000;
        String h = "{noop}x";
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('a-admin','A Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('a-staffer','A Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + "),"
                + "('a-gone','A Gone','" + h + "','STAFF',0,0,0,1,1," + now + "," + now + ")");
        LocalDate start = LocalDate.now(JST).minusDays(60);
        user("出勤架空一", now, start); user("出勤架空二", now, start);
        ev.accept("FIXTURE PASS staff=3 (ADMIN, STAFF, inactive STAFF), users=2");
    }

    private Status map(Status s) { return s; }
    private AttendanceRepository.WriteResult run(AttendanceJdbcRepository r, StaffPrincipal who, Command cmd, String address, AtomicInteger calls) {
        return r.change(who, cmd, Instant.now(), address, (snap, t) -> {
            if (calls != null) calls.incrementAndGet();
            var p = policy.plan(who, cmd, snap, t);
            return p.planned() ? new AttendanceRepository.Gate(Status.READY, p) : AttendanceRepository.Gate.reject(p.status());
        });
    }
    private static Command create(long user, LocalDate d, AttendanceType type, String s, String e, String contact, String note) {
        TimeEdit start = type == AttendanceType.ABSENT ? new TimeEdit(EditMode.REMOVE, null) : new TimeEdit(EditMode.MINUTE, s);
        TimeEdit end = type == AttendanceType.ABSENT || e == null ? new TimeEdit(EditMode.REMOVE, null) : new TimeEdit(EditMode.MINUTE, e);
        return new Command(Operation.CREATE, user, d, 0, 0, new Input(type, start, end, contact, note, false, null, null), "新規登録");
    }
    private static Command correct(long user, LocalDate d, long id, long ver, AttendanceType type, TimeEdit s, TimeEdit e, String note) {
        return new Command(Operation.CORRECT, user, d, id, ver, new Input(type, s, e, null, note, false, null, null), "修正理由");
    }
    private static Command simple(Operation op, long user, LocalDate d, long id, long ver) { return new Command(op, user, d, id, ver, null, "操作理由"); }
    private static final TimeEdit KEEP = new TimeEdit(EditMode.KEEP, null);

    void runAll() throws Exception {
        Clock clock = Clock.systemUTC();
        var repo = repo(clock);
        LocalDate day = LocalDate.now(JST).minusDays(1);

        // A1 create (onsite with and without end, absent)
        var a = run(repo, admin, create(u1, day, AttendanceType.ONSITE, "09:05", "17:30", null, "備考あり"), "127.0.0.1", null);
        check(a.status() == Status.CREATED && a.saved().id() > 0 && a.saved().version() == 1, "A1 create " + a.status());
        var b = run(repo, admin, create(u2, day, AttendanceType.ABSENT, null, null, "CONTACTED", null), null, null);
        var c2 = run(repo, admin, create(u2, day.minusDays(1), AttendanceType.ONSITE, "09:00", null, null, null), null, null);
        check(b.status() == Status.CREATED && c2.status() == Status.CREATED, "A1 variants " + b.status() + c2.status());
        long id1 = a.saved().id();
        check(scalar("SELECT COUNT(*) FROM attendance") == 3 && scalar("SELECT COUNT(*) FROM attendance_history WHERE operation_type='CREATE' AND before_data IS NULL") == 3
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type='ATTENDANCE_CREATE' AND target_type='ATTENDANCE'") == 3
                && scalar("SELECT COUNT(*) FROM attendance WHERE terminal_id IS NOT NULL OR start_method='QR' OR end_method='QR'") == 0
                && scalar("SELECT COUNT(*) FROM attendance WHERE id=" + id1 + " AND created_by_staff_id=1 AND note='備考あり' AND end_method='MANUAL'") == 1
                && text("SELECT details FROM operation_logs WHERE operation_type='ATTENDANCE_CREATE' ORDER BY id LIMIT 1").startsWith("warnings="), "A1 rows/history/audit");
        pass("A1", "create onsite / absent(contact) / onsite without end: row + history(CREATE) + audit, never QR/terminal");

        // A2 duplicate active refused
        String before = digest();
        check(run(repo, admin, create(u1, day, AttendanceType.ONSITE, "10:00", "11:00", null, null), null, null).status() == Status.ACTIVE_EXISTS && before.equals(digest()), "A2");
        pass("A2", "second active row for the same user/day is refused with no write");

        // A3 correct / unchanged / conflict
        var k = run(repo, admin, correct(u1, day, id1, 1, AttendanceType.ONSITE, KEEP, new TimeEdit(EditMode.MINUTE, "18:00"), "備考あり"), null, null);
        check(k.status() == Status.CORRECTED && k.saved().version() == 2 && scalar("SELECT COUNT(*) FROM attendance_history WHERE attendance_id=" + id1 + " AND operation_type='CORRECT' AND before_data IS NOT NULL") == 1, "A3 correct " + k.status());
        long logs = scalar("SELECT COUNT(*) FROM operation_logs"), hist = scalar("SELECT COUNT(*) FROM attendance_history");
        var same = run(repo, admin, correct(u1, day, id1, 2, AttendanceType.ONSITE, KEEP, KEEP, "備考あり"), null, null);
        check(same.status() == Status.UNCHANGED && scalar("SELECT version FROM attendance WHERE id=" + id1) == 2 && scalar("SELECT COUNT(*) FROM operation_logs") == logs && scalar("SELECT COUNT(*) FROM attendance_history") == hist, "A3 unchanged " + same.status());
        before = digest();
        check(run(repo, admin, correct(u1, day, id1, 1, AttendanceType.ONSITE, KEEP, new TimeEdit(EditMode.MINUTE, "19:00"), "x"), null, null).status() == Status.VERSION_CONFLICT && before.equals(digest()), "A3 conflict");
        check(run(repo, admin, correct(u1, day, 99999, 1, AttendanceType.ONSITE, KEEP, KEEP, null), null, null).status() == Status.NOT_FOUND && before.equals(digest()), "A3 not found");
        pass("A3", "correct bumps version + history(before/after); unchanged writes nothing; stale version / unknown id refused");

        // A4 delete (soft) + deleted visibility
        var del = run(repo, staffer, simple(Operation.DELETE, u1, day, id1, 2), null, null);
        check(del.status() == Status.DELETED && del.saved().isDeleted() && scalar("SELECT COUNT(*) FROM attendance WHERE id=" + id1 + " AND is_deleted=1 AND deleted_by_staff_id=2 AND deleted_at_epoch_ms IS NOT NULL") == 1
                && scalar("SELECT COUNT(*) FROM attendance_history WHERE attendance_id=" + id1 + " AND operation_type='DELETE'") == 1, "A4 delete " + del.status());
        check(repo.detail(staffer, id1, Instant.now()).status() == Status.DENIED, "A4 deleted detail hidden from STAFF");
        check(repo.detail(admin, id1, Instant.now()).status() == Status.READY, "A4 deleted detail for ADMIN");
        check(repo.list(staffer, new AttendanceRepository.ListCriteria(day, true, null, 1), Instant.now()).status() == Status.DENIED, "A4 deleted list hidden from STAFF");
        var dl = repo.list(admin, new AttendanceRepository.ListCriteria(day, true, null, 1), Instant.now());
        check(dl.status() == Status.READY && dl.total() == 1 && dl.rows().get(0).row().id() == id1, "A4 deleted list");
        pass("A4", "soft delete keeps the row and history; deleted rows are visible to ADMIN only");

        // A5 restore refused while a new active row exists; then restore works
        var again = run(repo, admin, create(u1, day, AttendanceType.ONSITE, "10:00", "11:00", null, null), null, null);
        check(again.status() == Status.CREATED, "A5 re-create " + again.status());
        before = digest();
        check(run(repo, admin, simple(Operation.RESTORE, u1, day, id1, 3), null, null).status() == Status.ACTIVE_EXISTS && before.equals(digest()), "A5 restore refused");
        check(run(repo, staffer, simple(Operation.RESTORE, u1, day, id1, 3), null, null).status() == Status.DENIED && before.equals(digest()), "A5 STAFF cannot restore");
        run(repo, admin, simple(Operation.DELETE, u1, day, again.saved().id(), 1), null, null);
        var rest = run(repo, admin, simple(Operation.RESTORE, u1, day, id1, 3), null, null);
        check(rest.status() == Status.RESTORED && !rest.saved().isDeleted() && rest.saved().deletedAtEpochMs() == null && rest.saved().version() == 4, "A5 restored " + rest.status());
        pass("A5", "restore: refused while another active row exists and for STAFF; works for ADMIN after the other row is deleted");

        // A6 detail / history / list
        var hr = repo.history(admin, id1, Instant.now());
        check(hr.status() == Status.READY && hr.rows().size() == 4 && hr.rows().get(0).operation().equals("CREATE") && hr.rows().get(3).operation().equals("RESTORE"), "A6 history " + hr.rows().size());
        var ls = repo.list(admin, new AttendanceRepository.ListCriteria(day, false, null, 99), Instant.now());
        check(ls.status() == Status.READY && ls.total() == 2 && ls.page() == 1 && ls.rows().get(0).row().userId() <= ls.rows().get(1).row().userId(), "A6 list clamp/order");
        var lu = repo.list(admin, new AttendanceRepository.ListCriteria(day, false, u2, 1), Instant.now());
        check(lu.total() == 1 && lu.rows().get(0).user().id() == u2, "A6 list by user");
        check(repo.detail(admin, 99999, Instant.now()).status() == Status.NOT_FOUND, "A6 detail not found");
        pass("A6", "history in order, list (clamp / order / user filter / join), detail not-found");

        // A7 authorization from the stored row
        before = digest();
        check(run(repo, gone, create(u2, day.minusDays(5), AttendanceType.ONSITE, "09:00", "10:00", null, null), null, null).status() == Status.DENIED, "A7 inactive");
        check(repo.list(gone, new AttendanceRepository.ListCriteria(day, false, null, 1), Instant.now()).status() == Status.DENIED, "A7 list denied");
        check(repo.read(gone, create(u2, day, AttendanceType.ONSITE, "09:00", "10:00", null, null), Instant.now()).status() == Status.DENIED, "A7 read denied");
        check(before.equals(digest()), "A7 no writes");
        pass("A7", "inactive staff denied for read, list and write");

        // A8 guard: once, refusal writes nothing
        var calls = new AtomicInteger();
        run(repo, admin, create(u2, day.minusDays(6), AttendanceType.ONSITE, "09:00", "10:00", null, null), null, calls);
        check(calls.get() == 1, "A8 guard calls " + calls.get());
        before = digest();
        var refused = repo.change(admin, create(u2, day.minusDays(7), AttendanceType.ONSITE, "09:00", "10:00", null, null), Instant.now(), null,
                (s, t) -> AttendanceRepository.Gate.reject(Status.RECONFIRM_REQUIRED));
        check(refused.status() == Status.RECONFIRM_REQUIRED && before.equals(digest()), "A8 refusal " + refused.status());
        pass("A8", "the guard runs exactly once under the locks; its refusal writes nothing");

        // A9 concurrency
        long idc = c2.saved().id();
        var pool = Executors.newFixedThreadPool(2); var gate = new CountDownLatch(1); var fs = new ArrayList<Future<AttendanceRepository.WriteResult>>();
        for (String t : List.of("17:00", "18:00")) fs.add(pool.submit(() -> { gate.await(); return run(repo(clock), admin, correct(u2, day.minusDays(1), idc, 1, AttendanceType.ONSITE, KEEP, new TimeEdit(EditMode.MINUTE, t), null), null, null); }));
        gate.countDown();
        var st = new ArrayList<Status>(); for (var f : fs) st.add(f.get(30, TimeUnit.SECONDS).status());
        pool.shutdown(); Collections.sort(st);
        check(st.equals(List.of(Status.CORRECTED, Status.VERSION_CONFLICT).stream().sorted().toList()) && scalar("SELECT version FROM attendance WHERE id=" + idc) == 2, "A9 " + st);
        pass("A9", "concurrent same-version corrections: exactly one wins, one VERSION_CONFLICT");

        // A10 history-write failure rolls the row change back
        before = digest();
        exec("CREATE TRIGGER trg_a10 BEFORE INSERT ON attendance_history FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='a10'");
        var failed = run(repo, admin, correct(u2, day.minusDays(1), idc, 2, AttendanceType.ONSITE, KEEP, new TimeEdit(EditMode.MINUTE, "20:00"), null), null, null);
        exec("DROP TRIGGER trg_a10");
        check(failed.status() == Status.ROLLED_BACK && before.equals(digest()), "A10 rollback " + failed.status());
        pass("A10", "a history-write failure rolls back the attendance change (ROLLED_BACK)");

        check(violations.isEmpty(), "CATALOG " + violations);
        ev.accept("CATALOG PASS no statement outside the approved attendance catalog, no parameter rule violations");
    }
}
