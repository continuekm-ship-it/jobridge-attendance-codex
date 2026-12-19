package jp.jobridge.attendance.config;

import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;

/**
 * QR-IMPL05: real-DB scenarios R0-R11 for the isolated QR test schema. Uses fictional fixtures only.
 * The application connection is checked against the three SQL catalogs (statement and every bound parameter).
 * Evidence lines carry no secrets, no tokens, no SQL parameters.
 */
final class QrRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }

    static final long START = Instant.parse("2026-12-19T00:00:00Z").toEpochMilli();
    private final Db db;
    private final Consumer<String> evidence;
    private final AtomicLong now = new AtomicLong(START);
    private final Clock clock = new Clock() {
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId z) { return this; }
        public Instant instant() { return Instant.ofEpochMilli(now.get()); } };
    private final String terminalToken = new QrTokenGenerator().generate();
    private final String userQr = new QrTokenGenerator().generate();
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());

    QrRealDbScenarios(Db db, Consumer<String> evidence) {
        this.db = db; this.evidence = evidence;
        for (var m : List.of(QrJdbcSql.templates(), QrPunchSql.templates(), QrAdminSql.templates()))
            m.forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }

    // ---------- helpers ----------
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    private String state() throws SQLException { return text("SELECT guard_state FROM qr_terminal_guard WHERE terminal_id=1"); }
    private long guardVersion() throws SQLException { return scalar("SELECT version FROM qr_terminal_guard WHERE terminal_id=1"); }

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
                                else if (!accepts(rules.get(i - 1), mm.getName(), aa[1])) violations.add("RULE_REJECT");
                            }
                            return mm.invoke(ps, aa);
                        } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
                    });
                }
                return m.invoke(real, a);
            } catch (java.lang.reflect.InvocationTargetException e) { throw e.getCause(); }
        });
    }
    private static boolean accepts(Object rule, String setter, Object value) {
        var p = (ApprovedJdbcOperations.Parameter) rule;
        return p.setter().equals(setter) && p.type().isInstance(value) && p.condition().test(value);
    }
    private ValidatingDataSource source() throws Exception {
        var s = mock(ValidatingDataSource.class);
        when(s.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenAnswer(inv -> {
            Function<Connection, Object> work = inv.getArgument(1);
            try (Connection c = db.app()) {
                c.setAutoCommit(false);
                c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                try { Object r = work.apply(checked(c)); c.commit(); return r; }
                catch (RuntimeException e) {
                    c.rollback();
                    e.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
                    throw e;
                }
            }
        });
        return s;
    }
    private QrGuardTrust trust() {
        var t = mock(QrGuardTrust.class);
        when(t.key()).thenReturn(new KeyMaterial(1, new byte[32], true));
        when(t.safety()).thenReturn(new StartupEvidence(RecoverySafetyPolicy.State.NORMAL, true, true, true, true, true, true, true, true));
        when(t.verifiedPostCsrf()).thenReturn(true);
        when(t.reconcileAdmin()).thenReturn(new QrGuardTrust.AdminEvidence(1, 4, true, "INITIAL_ACTIVATION"));
        return t;
    }
    private QrGuardService service() throws Exception { return new QrGuardService(new QrGuardJdbcRepository(source(), clock, trust())); }
    private QrGuardService.Display punch(QrGuardService s, String qr) {
        now.addAndGet(100); var r = s.reserve(1, terminalToken, qr); if (r == null) return null;
        now.addAndGet(100); return s.execute(1, terminalToken, r.requestId(), qr, r.version());
    }
    private void ack(QrGuardService s, QrGuardService.Display d) { now.addAndGet(3000); check(s.acknowledge(1, terminalToken, d.receipt()), "ACK_FAILED"); }
    private void release(QrGuardService s) throws SQLException {
        now.addAndGet(1000); check(s.reconcile(1, guardVersion()), "RECONCILE_REFUSED"); check("READY".equals(state()), "NOT_READY_AFTER_RELEASE"); }
    private void pass(String id, String what) { evidence.accept(id + " PASS " + what); }

    // ---------- fixtures (fictional only) ----------
    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM staff") == 0 && scalar("SELECT COUNT(*) FROM terminals") == 0 && scalar("SELECT COUNT(*) FROM users") == 0,
                "FIXTURE_TARGET_NOT_EMPTY");
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) "
                + "VALUES ('qrit-admin','QR-IT Admin','x','ADMIN',1,0,0,4,1,1,1)");
        exec("INSERT INTO terminals (terminal_name,token_hash,is_active,issued_at_epoch_ms,expires_at_epoch_ms,registered_by_staff_id,version) VALUES "
                + "('QRIT-Terminal','" + new TerminalAuthenticationService().hash(terminalToken) + "',1," + (START - 1000) + ","
                + (START - 1000 + TerminalAuthenticationService.LIFETIME_MS) + ",1,1)");
        exec("INSERT INTO users (name,enrollment_start_date,status,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ('QRIT-User','2026-04-01','ACTIVE',2,1,2)");
        exec("INSERT INTO qr_credentials (user_id,token_hash,issued_at_epoch_ms,issued_by_staff_id) VALUES (1,'" + new QrTokenGenerator().hash(userQr) + "',1,1)");
        exec("INSERT INTO user_schedules (user_id,effective_from_date,start_time,end_time,updated_by_staff_id,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES (1,'2026-04-01','09:00:00','17:00:00',1,1,1,1)");
        evidence.accept("FIXTURE PASS staff=1 terminal=1 user=1 credential=1 schedule=1");
    }

    // ---------- scenarios ----------
    void runAll() throws Exception {
        r0InitialGuard(); var s = service();
        r1PunchCycle(s); r2Cooldown(s); r3CheckOut(s); r4ReplayAndR11LookupReadOnly(s);
        r5Revoked(s); r6UnknownQr(s); r7AdminRelease(s);
        r8Concurrent(); r9ForcedFailure(); r10Mixed();
        check(violations.isEmpty(), "SQL_CATALOG_OR_RULE_VIOLATION " + violations);
        evidence.accept("CATALOG PASS no statement outside the approved catalogs, no parameter rule violations");
    }

    void r0InitialGuard() throws Exception {
        try (Connection c = db.app()) {
            c.setAutoCommit(false);
            new QrAdminJdbc(checked(c)).insertInitialGuard(1, START - 500);
            c.commit();
        }
        check("BLOCKED".equals(state()), "INITIAL_NOT_BLOCKED");
        var s = service();
        check(punch(s, userQr) == null, "BLOCKED_ALLOWED_PUNCH");
        release(s);
        pass("R0", "initial BLOCKED denies punches; administrator release -> READY");
    }
    void r1PunchCycle(QrGuardService s) throws Exception {
        var in = punch(s, userQr);
        check(in != null && in.result().type() == QrPunchResult.Type.CHECK_IN, "R1_NOT_CHECK_IN");
        check(scalar("SELECT COUNT(*) FROM attendance") == 1, "R1_ATTENDANCE_COUNT");
        check("RESULT_READY".equals(state()), "R1_NOT_RESULT_READY");
        check(punch(s, userQr) == null, "R1_SECOND_RESERVE_ALLOWED");
        ack(s, in); check("READY".equals(state()), "R1_NOT_READY");
        pass("R1", "reserve -> check-in -> RESULT_READY denies new -> acknowledge -> READY");
    }
    void r2Cooldown(QrGuardService s) throws Exception {
        var cd = punch(s, userQr);
        check(cd != null && cd.result().code() == QrPunchResult.Code.COOLDOWN, "R2_NOT_COOLDOWN");
        check(scalar("SELECT COUNT(*) FROM attendance") == 1, "R2_ATTENDANCE_CHANGED");
        ack(s, cd); pass("R2", "re-punch inside 60 s is COOLDOWN and writes no attendance");
    }
    void r3CheckOut(QrGuardService s) throws Exception {
        now.addAndGet(61_000);
        var out = punch(s, userQr);
        check(out != null && out.result().type() == QrPunchResult.Type.CHECK_OUT, "R3_NOT_CHECK_OUT");
        check(scalar("SELECT COUNT(*) FROM attendance") == 1 && scalar("SELECT version FROM attendance") == 2, "R3_ROW_SHAPE");
        ack(s, out); pass("R3", "check-out updates the same attendance row (version 2)");
    }
    void r4ReplayAndR11LookupReadOnly(QrGuardService s) throws Exception {
        String id = text("SELECT request_id FROM qr_requests WHERE result_code='SUCCESS' ORDER BY processed_at_epoch_ms LIMIT 1");
        long logs = scalar("SELECT COUNT(*) FROM operation_logs"), ver = guardVersion(), reqs = scalar("SELECT COUNT(*) FROM qr_requests");
        now.addAndGet(500);
        check(s.lookup(1, terminalToken, id, userQr) != null, "R11_LOOKUP_EMPTY");
        check(logs == scalar("SELECT COUNT(*) FROM operation_logs") && ver == guardVersion(), "R11_LOOKUP_WROTE");
        pass("R11", "lookup is read-only (no log, no guard change)");
        check(s.execute(1, terminalToken, id, userQr, 4) == null, "R4_REPLAY_EXECUTED");
        check(reqs == scalar("SELECT COUNT(*) FROM qr_requests"), "R4_REPLAY_WROTE");
        pass("R4", "same request id replay executes nothing and writes nothing");
    }
    private void invalidQrCase(QrGuardService s, String qr, String id) throws Exception {
        now.addAndGet(120_000);
        long att = scalar("SELECT COUNT(*) FROM attendance"), ver = scalar("SELECT version FROM attendance"), scan = scalar("SELECT COUNT(*) FROM qr_scan_state");
        long scanTime = scalar("SELECT last_success_at_epoch_ms FROM qr_scan_state WHERE user_id=1"), reqs = scalar("SELECT COUNT(*) FROM qr_requests");
        var d = punch(s, qr);
        check(d != null && d.result().code() == QrPunchResult.Code.INVALID_QR && d.result().userId() == null, id + "_NOT_INVALID_QR");
        check(att == scalar("SELECT COUNT(*) FROM attendance") && ver == scalar("SELECT version FROM attendance")
                && scan == scalar("SELECT COUNT(*) FROM qr_scan_state")
                && scanTime == scalar("SELECT last_success_at_epoch_ms FROM qr_scan_state WHERE user_id=1"), id + "_BUSINESS_ROWS_CHANGED");
        check(reqs + 1 == scalar("SELECT COUNT(*) FROM qr_requests")
                && scalar("SELECT COUNT(*) FROM qr_requests WHERE result_code='INVALID_QR' AND user_id IS NULL AND attendance_id IS NULL") >= 1, id + "_REQUEST_ROW");
        check("RESULT_READY".equals(state()), id + "_NOT_RESULT_READY:" + state());
        check(punch(s, userQr) == null, id + "_NEW_RESERVE_ALLOWED");
        ack(s, d);
        check("READY".equals(state()), id + "_NOT_READY");
    }
    void r5Revoked(QrGuardService s) throws Exception {
        exec("UPDATE qr_credentials SET revoked_at_epoch_ms=" + (START + 1) + ", revoked_by_staff_id=1 WHERE id=1");
        try { invalidQrCase(s, userQr, "R5"); }
        finally { exec("UPDATE qr_credentials SET revoked_at_epoch_ms=NULL, revoked_by_staff_id=NULL WHERE id=1"); }
        pass("R5", "revoked credential: stored INVALID_QR without user, no attendance/scan change, RESULT_READY -> acknowledge -> READY");
    }
    void r6UnknownQr(QrGuardService s) throws Exception {
        invalidQrCase(s, new QrTokenGenerator().generate(), "R6");
        pass("R6", "unknown QR: same stored INVALID_QR, no user disclosed, terminal returns to READY");
    }
    void r7AdminRelease(QrGuardService s) throws Exception {
        now.addAndGet(120_000);
        var r = s.reserve(1, terminalToken, userQr); check(r != null, "R7_RESERVE");
        check("RESERVED".equals(state()), "R7_NOT_RESERVED");
        release(s);
        check("QR_GUARD_ADMIN_RECONCILED".equals(text("SELECT operation_type FROM operation_logs ORDER BY id DESC LIMIT 1")), "R7_AUDIT_TYPE");
        check("STAFF".equals(text("SELECT actor_type FROM operation_logs ORDER BY id DESC LIMIT 1")), "R7_AUDIT_ACTOR");
        pass("R7", "administrator release of a stuck RESERVED request (staff locked first, evidence derived) -> READY with audit");
    }
    void r8Concurrent() throws Exception {
        now.addAndGet(120_000);
        var ex = Executors.newFixedThreadPool(4); var go = new CountDownLatch(1);
        List<Future<QrGuardService.Reservation>> f = new ArrayList<>();
        for (int i = 0; i < 4; i++) { var s = service(); f.add(ex.submit(() -> { go.await(); return s.reserve(1, terminalToken, userQr); })); }
        go.countDown();
        int ok = 0; for (var x : f) if (x.get(30, TimeUnit.SECONDS) != null) ok++;
        ex.shutdown();
        check(ok == 1, "R8_RESERVATIONS=" + ok);
        check("RESERVED".equals(state()), "R8_STATE");
        release(service());
        pass("R8", "4 concurrent reservations on one terminal -> exactly 1 accepted");
    }
    void r9ForcedFailure() throws Exception {
        var s = service();
        long att = scalar("SELECT COUNT(*) FROM attendance"), scan = scalar("SELECT COUNT(*) FROM qr_scan_state"), reqs = scalar("SELECT COUNT(*) FROM qr_requests");
        long ver = scalar("SELECT COALESCE(MAX(version),0) FROM attendance");
        long limit = scalar("SELECT COALESCE(MAX(processed_at_epoch_ms),0) FROM qr_requests");   // existing rows stay valid, the next save violates it
        exec("ALTER TABLE qr_requests ADD CONSTRAINT chk_qrit_force_fail CHECK (processed_at_epoch_ms <= " + limit + ")");
        try {
            now.addAndGet(120_000);
            check(punch(s, userQr) == null, "R9_RESULT_RETURNED");
        } finally { exec("ALTER TABLE qr_requests DROP CONSTRAINT chk_qrit_force_fail"); }
        check(att == scalar("SELECT COUNT(*) FROM attendance") && scan == scalar("SELECT COUNT(*) FROM qr_scan_state")
                && reqs == scalar("SELECT COUNT(*) FROM qr_requests") && ver == scalar("SELECT COALESCE(MAX(version),0) FROM attendance"), "R9_PARTIAL_WRITE");
        check("PROCESSING".equals(state()), "R9_STATE:" + state());
        release(s);
        pass("R9", "forced failure on final save rolled back attendance, scan state and request; guard PROCESSING; admin release");
    }
    void r10Mixed() throws Exception {
        now.addAndGet(120_000);
        var ex = Executors.newFixedThreadPool(6); var go = new CountDownLatch(1);
        List<Future<Integer>> f = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            final int k = i; var s = service();
            f.add(ex.submit(() -> { go.await(); int n = 0;
                for (int j = 0; j < 8; j++) {
                    try {
                        var r = s.reserve(1, terminalToken, userQr);
                        if (k % 3 == 0 && r != null) s.execute(1, terminalToken, r.requestId(), userQr, r.version());
                        else if (k % 3 == 1) s.reconcile(1, 1);
                        else if (r != null) s.lookup(1, terminalToken, r.requestId(), userQr);
                        n++;
                    } catch (RuntimeException e) { String m = String.valueOf(e) + e.getCause(); if (m.contains("1213") || m.toLowerCase().contains("deadlock")) throw e; }
                } return n; }));
        }
        go.countDown();
        for (var x : f) x.get(60, TimeUnit.SECONDS);
        ex.shutdown();
        pass("R10", "6 threads x 8 mixed operations: no deadlock error, no timeout");
    }
}
