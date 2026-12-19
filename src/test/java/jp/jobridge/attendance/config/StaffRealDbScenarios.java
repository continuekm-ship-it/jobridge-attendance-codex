package jp.jobridge.attendance.config;

import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.StaffManagementService;

/**
 * APP07 W07B-E real-DB scenarios at the service layer (QR-IMPL08). Fictional staff only, dedicated schema.
 * W07B (CSRF) is a web-filter property: here only "refusals leave the staff table unchanged" is proven.
 * Evidence lines carry no secret, hash or password.
 */
final class StaffRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }

    private static final String ADMIN_PW = "Fixture-Admin-Pass-0001", WORKER_PW = "Fixture-Worker-Pass-0001",
            RESET_PW = "Fixture-Reset-Pass-0002", REACT_PW = "Fixture-React-Pass-0003";
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final StaffPrincipal staffer = new StaffPrincipal(2, StaffRole.STAFF, 1, false);

    StaffRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        StaffManagementSql.combinedTemplates().forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }

    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    /** Everything that a staff write could change, as one digest (no value is printed). */
    private String digest() throws SQLException {
        return text("SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,login_id,name,password_hash,role,is_active,must_change_password,"
                + "failed_login_count,COALESCE(locked_until_epoch_ms,''),auth_version,version) ORDER BY id SEPARATOR ';')),'') FROM staff");
    }
    private long ver(String login) throws SQLException { return scalar("SELECT version FROM staff WHERE login_id='" + login + "'"); }
    private long id(String login) throws SQLException { return scalar("SELECT id FROM staff WHERE login_id='" + login + "'"); }
    private long auth(String login) throws SQLException { return scalar("SELECT auth_version FROM staff WHERE login_id='" + login + "'"); }
    private String hash(String login) throws SQLException { return text("SELECT password_hash FROM staff WHERE login_id='" + login + "'"); }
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
    private StaffManagementService service() throws Exception {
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
        return new StaffManagementService(new StaffJdbcRepository(s, Clock.systemUTC()), new PasswordHashService(), new AuthenticationAdmissionControl(), Clock.systemUTC());
    }

    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM staff") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        String h = new PasswordHashService().encode(ADMIN_PW);
        long now = System.currentTimeMillis();
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('w07-admin','W07 Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('w07-staffer','W07 Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + ")");
        ev.accept("FIXTURE PASS staff=2 (1 ADMIN, 1 STAFF)");
    }

    void runAll() throws Exception {
        var s = service();
        // ---- W07C: version guard ----
        check(s.create(admin, "w07-worker", "W07 Worker", StaffRole.STAFF, WORKER_PW, WORKER_PW, "127.0.0.1") == Status.SUCCESS, "C1_CREATE");
        check(ver("w07-worker") == 1 && scalar("SELECT must_change_password FROM staff WHERE login_id='w07-worker'") == 1, "C1_ROW");
        check(scalar("SELECT COUNT(*) FROM operation_logs WHERE result='SUCCESS'") >= 1, "C1_AUDIT");
        long w = id("w07-worker");
        pass("W07C-1", "create: row created with forced password change, success audit written");
        String d0 = digest();
        check(s.create(admin, "w07-worker", "Dup", StaffRole.STAFF, WORKER_PW, WORKER_PW, "127.0.0.1") == Status.DUPLICATE_LOGIN, "C2_DUP");
        check(d0.equals(digest()), "C2_CHANGED");
        pass("W07C-2", "duplicate login refused, staff table unchanged");
        check(s.rename(admin, w, 1, "W07 Worker Renamed", "127.0.0.1") == Status.SUCCESS, "C3_RENAME");
        check(ver("w07-worker") == 2, "C3_VERSION");
        String d1 = digest();
        var stale = s.rename(admin, w, 1, "W07 Stale Write", "127.0.0.1");
        check(stale == Status.CONFLICT, "C4_STALE_STATUS=" + stale);
        check(d1.equals(digest()), "C4_CHANGED");
        pass("W07C-3", "rename with the current version succeeds (version+1); stale version -> CONFLICT, row unchanged");
        // ---- W07D: deactivate / reactivate ----
        long a0 = auth("w07-worker");
        check(s.deactivate(admin, w, 2, "127.0.0.1") == Status.SUCCESS, "D1_DEACTIVATE");
        check(scalar("SELECT is_active FROM staff WHERE login_id='w07-worker'") == 0 && auth("w07-worker") == a0 + 1 && ver("w07-worker") == 3, "D1_ROW");
        String d2 = digest();
        var again = s.deactivate(admin, w, 3, "127.0.0.1");
        check(again != Status.SUCCESS, "D2_SECOND_DEACTIVATE=" + again);
        check(d2.equals(digest()), "D2_CHANGED");
        check(s.deactivate(admin, 1, ver("w07-admin"), "127.0.0.1") == Status.DENIED, "D3_SELF");
        check(d2.equals(digest()), "D3_CHANGED");
        pass("W07D-1", "deactivate: is_active=0, auth_version+1; second deactivate not a success; self-deactivation DENIED; table unchanged by the refusals");
        String before = hash("w07-worker");
        check(s.reactivate(admin, w, 3, REACT_PW, REACT_PW, "127.0.0.1") == Status.SUCCESS, "D4_REACTIVATE");
        check(scalar("SELECT is_active FROM staff WHERE login_id='w07-worker'") == 1 && scalar("SELECT must_change_password FROM staff WHERE login_id='w07-worker'") == 1
                && !before.equals(hash("w07-worker")) && auth("w07-worker") == a0 + 2, "D4_ROW");
        pass("W07D-2", "reactivate: new password hash, forced password change, auth_version+1");
        // ---- W07E: reset / authorization ----
        long wv = ver("w07-worker"); String h0 = hash("w07-worker"); long a1 = auth("w07-worker");
        String dBefore = digest();
        check(s.reset(staffer, w, wv, RESET_PW, RESET_PW, "127.0.0.1") == Status.DENIED, "E1_STAFF_RESET");
        check(s.create(staffer, "w07-intruder", "Intruder", StaffRole.STAFF, WORKER_PW, WORKER_PW, "127.0.0.1") == Status.DENIED, "E1_STAFF_CREATE");
        check(s.deactivate(staffer, w, wv, "127.0.0.1") == Status.DENIED, "E1_STAFF_DEACTIVATE");
        check(s.reset(admin, 1, ver("w07-admin"), RESET_PW, RESET_PW, "127.0.0.1") == Status.DENIED, "E1_SELF_RESET");
        check(s.reset(admin, w, wv, "short", "short", "127.0.0.1") == Status.INVALID_INPUT, "E1_SHORT_PW");
        check(s.reset(admin, w, wv, RESET_PW, RESET_PW + "x", "127.0.0.1") == Status.INVALID_INPUT, "E1_MISMATCH");
        check(dBefore.equals(digest()), "E1_CHANGED");
        check(scalar("SELECT COUNT(*) FROM staff WHERE login_id='w07-intruder'") == 0, "E1_INTRUDER");
        pass("W07E-1", "authorization/validation refusals (staff role, self reset, short or mismatched password) change nothing");
        check(s.reset(admin, w, wv - 1, RESET_PW, RESET_PW, "127.0.0.1") != Status.SUCCESS, "E2_STALE_RESET");
        check(dBefore.equals(digest()), "E2_CHANGED");
        check(s.reset(admin, w, wv, RESET_PW, RESET_PW, "127.0.0.1") == Status.SUCCESS, "E3_RESET");
        check(!h0.equals(hash("w07-worker")) && auth("w07-worker") == a1 + 1 && ver("w07-worker") == wv + 1
                && scalar("SELECT must_change_password FROM staff WHERE login_id='w07-worker'") == 1
                && scalar("SELECT failed_login_count FROM staff WHERE login_id='w07-worker'") == 0, "E3_ROW");
        pass("W07E-2", "stale reset refused; reset with current version: new hash, forced password change, auth_version+1");
        // ---- W07B (data part) and concurrency ----
        long audits = scalar("SELECT COUNT(*) FROM operation_logs");
        check(audits >= 6, "B_AUDITS=" + audits);
        pass("W07B", "refused requests never changed staff rows (digest equality at every refusal); audit rows present (" + audits + ")");
        long cv = ver("w07-worker");
        var ex = Executors.newFixedThreadPool(4); var go = new CountDownLatch(1);
        List<Future<Status>> f = new ArrayList<>();
        for (int i = 0; i < 4; i++) { final int k = i; var svc = service(); f.add(ex.submit(() -> { go.await(); return svc.rename(admin, w, cv, "W07 Race " + k, "127.0.0.1"); })); }
        go.countDown();
        int ok = 0; for (var x : f) if (x.get(30, TimeUnit.SECONDS) == Status.SUCCESS) ok++;
        ex.shutdown();
        check(ok == 1 && ver("w07-worker") == cv + 1, "CONC_SUCCESSES=" + ok);
        pass("W07-CONC", "4 concurrent renames on one version: exactly 1 succeeds, version+1");
        check(violations.isEmpty(), "SQL_CATALOG_OR_RULE_VIOLATION " + violations);
        ev.accept("CATALOG PASS no statement outside the approved staff catalog, no parameter rule violations");
    }
}
