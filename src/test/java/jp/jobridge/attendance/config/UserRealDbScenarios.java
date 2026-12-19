package jp.jobridge.attendance.config;

import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.dto.UserManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Operation;
import jp.jobridge.attendance.service.UserChangePolicy.Confirmation;
import jp.jobridge.attendance.service.UserChangePolicy.Input;

/** QR-IMPL10 real-DB scenarios for UserJdbcRepository (fictional users only, dedicated schema, no secret printed).
 * Every statement and bound parameter of the application connection is checked against the user SQL catalog. */
final class UserRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final StaffPrincipal staffer = new StaffPrincipal(2, StaffRole.STAFF, 1, false);
    private final StaffPrincipal gone = new StaffPrincipal(3, StaffRole.STAFF, 1, false);
    private final StaffPrincipal wrongVersion = new StaffPrincipal(2, StaffRole.STAFF, 9, false);

    UserRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        UserJdbcSql.templates().forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    private String digest() throws SQLException {
        return text("SELECT CONCAT_WS('/',(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,name,COALESCE(name_kana,''),enrollment_start_date,COALESCE(enrollment_end_date,''),status,version,updated_at_epoch_ms) ORDER BY id)),'') FROM users),"
                + "(SELECT COUNT(*) FROM user_status_history),(SELECT COUNT(*) FROM operation_logs),(SELECT COUNT(*) FROM qr_credentials WHERE revoked_at_epoch_ms IS NULL))");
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
    private UserJdbcRepository repo(Clock clock) throws Exception {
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
        return new UserJdbcRepository(s, clock);
    }

    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM users") == 0 && scalar("SELECT COUNT(*) FROM staff") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        long now = System.currentTimeMillis();
        String h = "{noop}x"; // never used to log in here
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('u-admin','U Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('u-staffer','U Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + "),"
                + "('u-gone','U Gone','" + h + "','STAFF',0,0,0,1,1," + now + "," + now + ")");
        ev.accept("FIXTURE PASS staff=3 (ADMIN, STAFF, inactive STAFF)");
    }

    private static Input in(String name, String kana, LocalDate start, LocalDate end, UserStatus st) { return new Input(name, kana, start, end, st); }
    private static Binding create(Input i, Set<Confirmation> r) { return new Binding(Operation.CREATE, 0, 0, i, null, r); }
    private static Binding upd(long id, long v, Input i, Set<Confirmation> r) { return new Binding(Operation.UPDATE, id, v, i, null, r); }

    void runAll() throws Exception {
        Clock clock = Clock.systemUTC();
        var repo = repo(clock);
        Instant req = clock.instant();
        LocalDate d0 = LocalDate.of(2026, 4, 1);

        // U1 create with every nullable variant
        var a = repo.change(staffer, create(in("架空一郎", "カクウイチロウ", d0, null, UserStatus.ACTIVE), Set.of()), req, "127.0.0.1");
        check(a.status() == Status.CREATED && a.userId() != null, "U1 create " + a);
        var b = repo.change(admin, create(in("架空二郎", null, d0, LocalDate.of(2027, 3, 31), UserStatus.ACTIVE), Set.of()), req, null);
        check(b.status() == Status.CREATED, "U1 create2 " + b);
        var cc = repo.change(admin, create(in("架空三郎", "カクウサブロウ", d0, LocalDate.of(2027, 3, 31), UserStatus.ACTIVE), Set.of()), req, null);
        var dd = repo.change(admin, create(in("架空四郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req, null);
        check(cc.status() == Status.CREATED && dd.status() == Status.CREATED, "U1 variants");
        check(scalar("SELECT COUNT(*) FROM users") == 4 && scalar("SELECT COUNT(*) FROM user_status_history") == 4
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type='USER_CREATE' AND target_type='USER' AND result='SUCCESS'") == 4, "U1 rows/history/audit");
        check(scalar("SELECT COUNT(*) FROM operation_logs WHERE source_address='127.0.0.1'") == 1, "U1 address audit");
        pass("U1", "create x4 nullable variants: user + first history + success audit in one transaction");

        // U2 duplicate name needs confirmation; stale reasons refused without writes
        String before = digest();
        var dup = repo.change(admin, create(in("架空一郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req, null);
        check(dup.status() == Status.RECONFIRM_REQUIRED && before.equals(digest()), "U2 duplicate unconfirmed " + dup);
        var dupOk = repo.change(admin, create(in("架空一郎", null, d0, null, UserStatus.ACTIVE), Set.of(Confirmation.DUPLICATE_NAME)), req, null);
        check(dupOk.status() == Status.CREATED, "U2 confirmed duplicate " + dupOk);
        var extra = repo.change(admin, create(in("架空五郎", null, d0, null, UserStatus.ACTIVE), Set.of(Confirmation.DUPLICATE_NAME)), req, null);
        check(extra.status() == Status.RECONFIRM_REQUIRED, "U2 extra reason refused " + extra);
        pass("U2", "duplicate name and stale confirmation reasons are refused without any write");

        // U3 search/detail
        var list = repo.search(admin, new UserRepository.SearchCriteria(null, null, 1), req);
        check(list.status() == Status.SUCCESS && list.total() == 5 && list.users().size() == 5, "U3 list " + list);
        var like = repo.search(admin, new UserRepository.SearchCriteria("%三郎%", null, 1), req);
        check(like.total() == 1, "U3 like");
        var kana = repo.search(admin, new UserRepository.SearchCriteria("%カクウサブ%", UserStatus.ACTIVE, 99), req);
        check(kana.total() == 1 && kana.page() == 1, "U3 kana + page clamp");
        var none = repo.search(admin, new UserRepository.SearchCriteria("%!%%", null, 1), req);
        check(none.total() == 0 && none.page() == 1, "U3 escape of literal percent");
        long id1 = a.userId();
        var det = repo.detail(admin, id1, req);
        check(det.status() == Status.SUCCESS && det.histories().size() == 1 && det.user().id() == id1, "U3 detail");
        check(repo.detail(admin, 99999, req).status() == Status.NOT_FOUND, "U3 detail not found");
        pass("U3", "search (name/kana/status/page clamp/escape), detail, not-found");

        // U4 update: name only = no history; status = history; QR revoked on terminal status
        long now = System.currentTimeMillis();
        exec("INSERT INTO qr_credentials (user_id,token_hash,issued_at_epoch_ms,issued_by_staff_id) VALUES (" + id1 + ",'" + "a".repeat(64) + "'," + (now - 1000) + ",1)");
        var u1 = repo.change(admin, upd(id1, 1, in("架空一郎改", "カクウイチロウ", d0, null, UserStatus.ACTIVE), Set.of()), req, null);
        check(u1.status() == Status.UPDATED && scalar("SELECT COUNT(*) FROM user_status_history WHERE user_id=" + id1) == 1
                && scalar("SELECT version FROM users WHERE id=" + id1) == 2, "U4 rename " + u1);
        var u2 = repo.change(admin, upd(id1, 2, in("架空一郎改", "カクウイチロウ", d0, LocalDate.of(2027, 3, 31), UserStatus.SUSPENDED), Set.of(Confirmation.STATUS_CHANGE)), req, "::1");
        check(u2.status() == Status.UPDATED && scalar("SELECT COUNT(*) FROM user_status_history WHERE user_id=" + id1) == 2
                && scalar("SELECT COUNT(*) FROM qr_credentials WHERE user_id=" + id1 + " AND revoked_at_epoch_ms IS NULL") == 1, "U4 suspend keeps QR " + u2);
        var u3 = repo.change(admin, upd(id1, 3, in("架空一郎改", "カクウイチロウ", d0, LocalDate.of(2027, 3, 31), UserStatus.GRADUATED), Set.of(Confirmation.STATUS_CHANGE)), req, null);
        check(u3.status() == Status.UPDATED && scalar("SELECT COUNT(*) FROM qr_credentials WHERE user_id=" + id1 + " AND revoked_at_epoch_ms IS NULL") == 0
                && scalar("SELECT COUNT(*) FROM qr_credentials WHERE user_id=" + id1 + " AND revoked_by_staff_id=1 AND revoked_at_epoch_ms IS NOT NULL") == 1
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type='USER_QR_REVOKE_ON_STATUS' AND target_id='" + id1 + "'") == 1
                && scalar("SELECT COUNT(*) FROM user_status_history WHERE user_id=" + id1) == 3, "U4 graduate revokes QR " + u3);
        pass("U4", "rename (no history), suspend (history, QR kept), graduate (history + QR revoked + audit)");

        // U5 unchanged = audit only; conflict = nothing
        long logs = scalar("SELECT COUNT(*) FROM operation_logs");
        var same = repo.change(admin, upd(id1, 4, in("架空一郎改", "カクウイチロウ", d0, LocalDate.of(2027, 3, 31), UserStatus.GRADUATED), Set.of()), req, null);
        check(same.status() == Status.UNCHANGED && scalar("SELECT version FROM users WHERE id=" + id1) == 4
                && scalar("SELECT COUNT(*) FROM operation_logs") == logs + 1, "U5 unchanged " + same);
        before = digest();
        var stale = repo.change(admin, upd(id1, 1, in("別名", null, d0, null, UserStatus.ACTIVE), Set.of(Confirmation.STATUS_CHANGE)), req, null);
        check(stale.status() == Status.CONFLICT && before.equals(digest()), "U5 version conflict " + stale);
        var missing = repo.change(admin, upd(99999, 1, in("別名", null, d0, null, UserStatus.ACTIVE), Set.of()), req, null);
        check(missing.status() == Status.NOT_FOUND && before.equals(digest()), "U5 not found");
        pass("U5", "unchanged writes only an audit row; stale version and unknown id change nothing");

        // U6 authorization re-checked against the stored row
        before = digest();
        check(repo.change(gone, create(in("架空六郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req, null).status() == Status.DENIED, "U6 inactive staff");
        check(repo.change(wrongVersion, create(in("架空六郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req, null).status() == Status.DENIED, "U6 stale auth version");
        check(repo.search(gone, new UserRepository.SearchCriteria(null, null, 1), req).status() == Status.DENIED, "U6 search denied");
        check(repo.detail(wrongVersion, id1, req).status() == Status.DENIED, "U6 detail denied");
        check(repo.preview(gone, create(in("架空六郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req).status() == Status.DENIED, "U6 preview denied");
        check(before.equals(digest()), "U6 no writes");
        pass("U6", "inactive staff and stale auth_version are denied for read, preview and write, with no writes");

        // U7 preview
        var pv = repo.preview(admin, upd(id1, 4, in("架空二郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req);
        check(pv.status() == Status.READY && pv.current().id() == id1 && pv.latest() != null && pv.activeQrCount() == 0 && pv.sameName(), "U7 preview");
        var pc = repo.preview(admin, create(in("全く新しい名前", null, d0, null, UserStatus.ACTIVE), Set.of()), req);
        check(pc.status() == Status.READY && !pc.sameName() && pc.current() == null, "U7 preview create");
        check(repo.preview(admin, upd(99999, 1, in("x", null, d0, null, UserStatus.ACTIVE), Set.of()), req).status() == Status.NOT_FOUND, "U7 not found");
        pass("U7", "preview for create/update/not-found");

        // U8 concurrency: two writers with the same expected version -> one UPDATED, one CONFLICT
        long id2 = b.userId(); long v2 = scalar("SELECT version FROM users WHERE id=" + id2);
        var pool = Executors.newFixedThreadPool(2); var gate = new CountDownLatch(1); var results = new ArrayList<Future<UserRepository.WriteResult>>();
        for (String nm : List.of("並行甲", "並行乙")) results.add(pool.submit(() -> { gate.await(); return repo(clock).change(admin, upd(id2, v2, in(nm, null, d0, LocalDate.of(2027, 3, 31), UserStatus.ACTIVE), Set.of()), req, null); }));
        gate.countDown();
        var statuses = new ArrayList<Status>(); for (var f : results) statuses.add(f.get(30, TimeUnit.SECONDS).status());
        pool.shutdown();
        Collections.sort(statuses);
        check(statuses.equals(List.of(Status.UPDATED, Status.CONFLICT).stream().sorted().toList()) && scalar("SELECT version FROM users WHERE id=" + id2) == v2 + 1, "U8 concurrent " + statuses);
        pass("U8", "concurrent same-version updates: exactly one wins, one CONFLICT");

        // U9 rollback on failure (audit insert refused) leaves no partial write
        before = digest();
        exec("CREATE TRIGGER trg_u9 BEFORE INSERT ON operation_logs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='u9'");
        var failed = repo.change(admin, create(in("架空七郎", null, d0, null, UserStatus.ACTIVE), Set.of()), req, null);
        exec("DROP TRIGGER trg_u9");
        check(failed.status() == Status.ROLLED_BACK && before.equals(digest()), "U9 rollback " + failed);
        pass("U9", "an audit-write failure rolls back user, history and QR changes (ROLLED_BACK)");

        check(violations.isEmpty(), "CATALOG " + violations);
        ev.accept("CATALOG PASS no statement outside the approved user catalog, no parameter rule violations");
    }
}
