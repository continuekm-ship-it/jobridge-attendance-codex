package jp.jobridge.attendance.config;

import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import jp.jobridge.attendance.repository.TerminalRepository.*;
import jp.jobridge.attendance.service.QrCredentialService;
import jp.jobridge.attendance.service.QrTokenGenerator;
import jp.jobridge.attendance.service.TerminalRegistrationService;

/** QR-IMPL20 real-DB scenarios for terminal and QR-credential persistence (fictional rows only, dedicated schema, no secret printed).
 * Every statement and bound parameter is checked against the union of the terminal, QR-credential and QR-admin catalogs. */
final class TerminalQrCredentialRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final TerminalRegistrationService terminalPlans = new TerminalRegistrationService();
    private final QrCredentialService credentialPlans = new QrCredentialService();
    private final QrTokenGenerator tokens = new QrTokenGenerator();

    TerminalQrCredentialRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        for (var t : List.of(TerminalJdbcSql.templates(), QrCredentialJdbcSql.templates(), QrAdminSql.templates())) t.forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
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
    private ValidatingDataSource source() throws Exception {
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
        return s;
    }

    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM staff") == 0 && scalar("SELECT COUNT(*) FROM terminals") == 0 && scalar("SELECT COUNT(*) FROM users") == 0
                && scalar("SELECT COUNT(*) FROM operation_logs") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        long now = System.currentTimeMillis() - 3_600_000;
        String h = "{noop}x";
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('t-admin','T Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('t-staffer','T Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + "),"
                + "('t-gone','T Gone','" + h + "','STAFF',0,0,0,1,1," + now + "," + now + ")");
        exec("INSERT INTO users (name,enrollment_start_date,status,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('Fictional One','2026-04-01','ACTIVE',1," + now + "," + now + "),"
                + "('Fictional Two','2026-04-01','ACTIVE',1," + now + "," + now + "),"
                + "('Fictional Three','2026-04-01','GRADUATED',1," + now + "," + now + ")");
        ev.accept("FIXTURE PASS staff=3 (ADMIN, STAFF, inactive STAFF), users=3 (2 ACTIVE, 1 GRADUATED), terminals=0, qr_credentials=0");
    }

    private Terminal terminal(long id) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT id, terminal_name, token_hash, is_active, issued_at_epoch_ms, expires_at_epoch_ms, registered_by_staff_id, revoked_at_epoch_ms, revoked_by_staff_id, version FROM terminals WHERE id = " + id)) {
            r.next();
            long rev = r.getLong("revoked_at_epoch_ms"); Long revAt = r.wasNull() ? null : rev;
            long by = r.getLong("revoked_by_staff_id"); Long revBy = r.wasNull() ? null : by;
            return new Terminal(r.getLong("id"), r.getString("terminal_name"), r.getString("token_hash"), r.getInt("is_active") == 1, r.getLong("issued_at_epoch_ms"),
                    r.getLong("expires_at_epoch_ms"), r.getLong("registered_by_staff_id"), revAt, revBy, r.getLong("version"));
        }
    }
    private User user(long id) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT id,name,name_kana,enrollment_start_date,enrollment_end_date,status,version,created_at_epoch_ms,updated_at_epoch_ms FROM users WHERE id = " + id)) {
            r.next();
            return new User(r.getLong("id"), r.getString("name"), r.getString("name_kana"), java.time.LocalDate.parse(r.getString("enrollment_start_date")), null,
                    UserStatus.valueOf(r.getString("status")), r.getLong("version"), r.getLong("created_at_epoch_ms"), r.getLong("updated_at_epoch_ms"));
        }
    }
    private QrCredentialRepository.Active active(long userId) throws SQLException {
        try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT id, user_id, token_hash, issued_at_epoch_ms FROM qr_credentials WHERE user_id = " + userId + " AND revoked_at_epoch_ms IS NULL")) {
            return r.next() ? new QrCredentialRepository.Active(r.getLong(1), r.getLong(2), r.getString(3), r.getLong(4)) : null;
        }
    }
    private String digest() throws SQLException {
        return text("SELECT CONCAT_WS('/',(SELECT COUNT(*) FROM terminals),(SELECT COUNT(*) FROM qr_terminal_guard),(SELECT COUNT(*) FROM qr_credentials),(SELECT COUNT(*) FROM operation_logs),"
                + "(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,token_hash,is_active,version,revoked_at_epoch_ms) ORDER BY id)),'') FROM terminals),"
                + "(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,token_hash,revoked_at_epoch_ms) ORDER BY id)),'') FROM qr_credentials))");
    }
    private TerminalRegistrationService.Plan tPlan(Operation op, long staff, long auth, Terminal prev, long now, String token, String name) {
        long id = prev == null ? 0 : prev.id(), ver = prev == null ? 0 : prev.version();
        var intent = new Intent(op, staff, auth, id, ver, name);
        return terminalPlans.plan(intent, new AdminSnapshot(staff, auth, true), prev, now, token);
    }
    private QrCredentialService.Plan qPlan(QrCredentialRepository.Operation op, User u, QrCredentialRepository.Active a, long staff, long now, String token) {
        return credentialPlans.plan(op, u, a, staff, now, token);
    }

    void runAll() throws Exception {
        var src = source();
        var terminals = new TerminalJdbcRepository(src, Clock.systemUTC());
        var creds = new QrCredentialJdbcRepository(src, Clock.systemUTC());
        long now = System.currentTimeMillis();

        // T1 register
        String tok1 = tokens.generate();
        var p1 = tPlan(Operation.REGISTER, 1, 1, null, now, tok1, "Front desk");
        check(p1.decision() == TerminalRegistrationService.Decision.READY, "T1 plan");
        var r1 = terminals.write(p1);
        check(r1.outcome() == Outcome.COMMITTED && r1.version() == 1 && r1.terminalId() > 0, "T1 committed " + r1);
        long tid = r1.terminalId();
        var t1 = terminal(tid);
        check(t1.active() && t1.version() == 1 && t1.tokenHash().equals(p1.newHash()) && t1.registeredByStaffId() == 1 && t1.issuedAtEpochMs() == now
                && t1.expiresAtEpochMs() == p1.expiresAt() && t1.revokedAtEpochMs() == null, "T1 terminal row");
        check(text("SELECT CONCAT_WS('/',guard_state,stop_reason,version,COALESCE(pending_request_hash,'-')) FROM qr_terminal_guard WHERE terminal_id = " + tid).equals("BLOCKED/INITIAL/1/-"), "T1 guard starts BLOCKED/INITIAL");
        check(scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'TERMINAL_REGISTER' AND actor_type = 'STAFF' AND actor_id = 1 AND target_id = '" + tid + "' AND result = 'SUCCESS'") == 1
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'QR_GUARD_INITIALIZED' AND target_id = '" + tid + "'") == 1, "T1 audits");
        check(scalar("SELECT COUNT(*) FROM terminals WHERE token_hash = '" + tok1 + "'") == 0, "T1 raw token never stored");
        pass("T1", "register: terminal row, guard BLOCKED/INITIAL v1 and two success audits in one transaction; raw token not stored");

        // T2 duplicate hash -> rolled back, nothing changed
        String before = digest();
        var dup = terminals.write(tPlan(Operation.REGISTER, 1, 1, null, System.currentTimeMillis(), tok1, "Second desk"));
        check(dup.outcome() == Outcome.ROLLED_BACK && before.equals(digest()), "T2 duplicate hash " + dup);
        pass("T2", "same token registered twice: ROLLED_BACK, no row, guard or audit added");

        // T3 reissue
        String tok2 = tokens.generate();
        long n3 = System.currentTimeMillis();
        var p3 = tPlan(Operation.REISSUE, 1, 1, t1, n3, tok2, t1.terminalName());
        check(p3.decision() == TerminalRegistrationService.Decision.READY, "T3 plan");
        var r3 = terminals.write(p3);
        check(r3.outcome() == Outcome.COMMITTED && r3.terminalId() == tid && r3.version() == 2, "T3 committed " + r3);
        var t3 = terminal(tid);
        check(t3.active() && t3.version() == 2 && t3.tokenHash().equals(p3.newHash()) && !t3.tokenHash().equals(t1.tokenHash()) && t3.issuedAtEpochMs() == n3
                && t3.registeredByStaffId() == 1, "T3 row");
        check(text("SELECT CONCAT_WS('/',guard_state,stop_reason,version) FROM qr_terminal_guard WHERE terminal_id = " + tid).equals("BLOCKED/INITIAL/1"), "T3 guard untouched");
        check(scalar("SELECT COUNT(*) FROM terminals WHERE token_hash = '" + t1.tokenHash() + "'") == 0
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'TERMINAL_REISSUE' AND target_id = '" + tid + "'") == 1, "T3 old hash gone, audit");
        pass("T3", "reissue: new hash/expiry/version, old hash gone, guard untouched, audit");

        // T4 stale previous
        before = digest();
        var stale = terminals.write(tPlan(Operation.REISSUE, 1, 1, t1, System.currentTimeMillis(), tokens.generate(), t1.terminalName()));
        check(stale.outcome() == Outcome.NOT_STARTED && before.equals(digest()), "T4 stale " + stale);
        pass("T4", "stale previous row: NOT_STARTED, nothing written");

        // T5 denied
        before = digest();
        check(terminals.write(tPlan(Operation.REISSUE, 2, 1, t3, System.currentTimeMillis(), tokens.generate(), t3.terminalName())).outcome() == Outcome.NOT_STARTED, "T5 STAFF role");
        check(terminals.write(tPlan(Operation.REISSUE, 3, 1, t3, System.currentTimeMillis(), tokens.generate(), t3.terminalName())).outcome() == Outcome.NOT_STARTED, "T5 inactive");
        check(terminals.write(tPlan(Operation.REISSUE, 1, 2, t3, System.currentTimeMillis(), tokens.generate(), t3.terminalName())).outcome() == Outcome.NOT_STARTED, "T5 auth version");
        check(terminals.write(tPlan(Operation.REGISTER, 2, 1, null, System.currentTimeMillis(), tokens.generate(), "Back desk")).outcome() == Outcome.NOT_STARTED, "T5 STAFF register");
        check(before.equals(digest()), "T5 nothing written");
        pass("T5", "re-authorized against the stored staff row: STAFF role / inactive / stale authVersion all NOT_STARTED, nothing written");

        // T6 plan time outside the window
        before = digest();
        check(terminals.write(tPlan(Operation.REGISTER, 1, 1, null, System.currentTimeMillis() + 600_000, tokens.generate(), "Future desk")).outcome() == Outcome.NOT_STARTED, "T6 future");
        check(terminals.write(tPlan(Operation.REGISTER, 1, 1, null, System.currentTimeMillis() - 120_000, tokens.generate(), "Old desk")).outcome() == Outcome.NOT_STARTED, "T6 old");
        check(before.equals(digest()), "T6 nothing written");
        pass("T6", "plan time in the future or older than one minute: NOT_STARTED");

        // T7 failure injection on the audit insert -> everything rolled back (terminal and guard too)
        exec("CREATE TRIGGER t7_fail BEFORE INSERT ON operation_logs FOR EACH ROW BEGIN IF NEW.operation_type = 'TERMINAL_REGISTER' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'injected'; END IF; END");
        try {
            before = digest();
            var failed = terminals.write(tPlan(Operation.REGISTER, 1, 1, null, System.currentTimeMillis(), tokens.generate(), "Injected desk"));
            check(failed.outcome() == Outcome.ROLLED_BACK && before.equals(digest()), "T7 rollback " + failed);
        } finally { exec("DROP TRIGGER t7_fail"); }
        pass("T7", "audit insert failure: ROLLED_BACK, no terminal, guard or audit row left");

        // T8 revoke, then reissue of a revoked terminal is refused
        var p8 = tPlan(Operation.REVOKE, 1, 1, t3, System.currentTimeMillis(), null, t3.terminalName());
        check(p8.decision() == TerminalRegistrationService.Decision.READY, "T8 plan");
        var r8 = terminals.write(p8);
        check(r8.outcome() == Outcome.COMMITTED && r8.version() == 3, "T8 committed " + r8);
        var t8 = terminal(tid);
        check(!t8.active() && t8.revokedByStaffId() == 1 && t8.revokedAtEpochMs() != null && t8.version() == 3 && t8.tokenHash().equals(t3.tokenHash()), "T8 row");
        check(scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'TERMINAL_REVOKE' AND target_id = '" + tid + "'") == 1, "T8 audit");
        before = digest();
        check(terminals.write(tPlan(Operation.REISSUE, 1, 1, t8, System.currentTimeMillis(), tokens.generate(), t8.terminalName())).outcome() == Outcome.NOT_STARTED && before.equals(digest()), "T8 revoked reissue");
        pass("T8", "revoke: inactive, revoked_by/at set, version 3, audit; reissue of a revoked terminal NOT_STARTED");

        // Q1 issue
        var u1 = user(1);
        String qt1 = tokens.generate();
        var q1 = qPlan(QrCredentialRepository.Operation.ISSUE, u1, null, 1, System.currentTimeMillis(), qt1);
        check(q1.decision() == QrCredentialService.Decision.READY, "Q1 plan");
        var w1 = creds.write(q1, 1);
        check(w1.outcome() == QrCredentialRepository.Outcome.COMMITTED && w1.credentialId() > 0, "Q1 committed " + w1);
        var a1 = active(1);
        check(a1 != null && a1.id() == w1.credentialId() && a1.tokenHash().equals(q1.newHash()), "Q1 row");
        check(scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'QR_ISSUE' AND target_type = 'QR_CREDENTIAL' AND target_id = '" + a1.id() + "' AND actor_id = 1") == 1
                && scalar("SELECT COUNT(*) FROM qr_credentials WHERE token_hash = '" + qt1 + "'") == 0, "Q1 audit, raw token not stored");
        pass("Q1", "issue: one active credential, hash only, audit with the credential id");

        // Q2 reissue
        var q2 = qPlan(QrCredentialRepository.Operation.REISSUE, u1, a1, 1, System.currentTimeMillis(), tokens.generate());
        var w2 = creds.write(q2, 1);
        check(w2.outcome() == QrCredentialRepository.Outcome.COMMITTED && w2.credentialId() != a1.id(), "Q2 committed " + w2);
        var a2 = active(1);
        check(a2.id() == w2.credentialId() && !a2.tokenHash().equals(a1.tokenHash()) && scalar("SELECT COUNT(*) FROM qr_credentials WHERE user_id = 1") == 2
                && scalar("SELECT COUNT(*) FROM qr_credentials WHERE user_id = 1 AND revoked_at_epoch_ms IS NULL") == 1
                && scalar("SELECT COUNT(*) FROM qr_credentials WHERE id = " + a1.id() + " AND revoked_by_staff_id = 1 AND revoked_at_epoch_ms IS NOT NULL") == 1, "Q2 rows");
        check(scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'QR_REISSUE' AND target_id = '" + a2.id() + "'") == 1, "Q2 audit");
        pass("Q2", "reissue: old credential revoked (by/at), new one active, exactly one active, audit");

        // Q3 stale / version / eligibility races
        before = digest();
        check(creds.write(qPlan(QrCredentialRepository.Operation.REISSUE, u1, a1, 1, System.currentTimeMillis(), tokens.generate()), 1).outcome() == QrCredentialRepository.Outcome.NOT_STARTED, "Q3 stale previous");
        exec("UPDATE users SET version = 2 WHERE id = 1");
        check(creds.write(qPlan(QrCredentialRepository.Operation.REISSUE, u1, a2, 1, System.currentTimeMillis(), tokens.generate()), 1).outcome() == QrCredentialRepository.Outcome.NOT_STARTED, "Q3 user version");
        exec("UPDATE users SET version = 1 WHERE id = 1");
        var u2 = user(2);
        var q3 = qPlan(QrCredentialRepository.Operation.ISSUE, u2, null, 1, System.currentTimeMillis(), tokens.generate());
        exec("UPDATE users SET status = 'GRADUATED' WHERE id = 2");
        check(creds.write(q3, 1).outcome() == QrCredentialRepository.Outcome.NOT_STARTED, "Q3 became ineligible");
        exec("UPDATE users SET status = 'ACTIVE' WHERE id = 2");
        check(before.equals(digest()), "Q3 nothing written");
        pass("Q3", "stale credential, changed user version, user became ineligible after planning: all NOT_STARTED, nothing written");

        // Q4 denied
        before = digest();
        var q4 = qPlan(QrCredentialRepository.Operation.ISSUE, u2, null, 3, System.currentTimeMillis(), tokens.generate());
        check(creds.write(q4, 1).outcome() == QrCredentialRepository.Outcome.NOT_STARTED, "Q4 inactive staff");
        var q4b = qPlan(QrCredentialRepository.Operation.ISSUE, u2, null, 1, System.currentTimeMillis(), tokens.generate());
        check(creds.write(q4b, 2).outcome() == QrCredentialRepository.Outcome.NOT_STARTED, "Q4 stale authVersion");
        check(creds.write(q4b, 0).outcome() == QrCredentialRepository.Outcome.NOT_STARTED, "Q4 invalid authVersion");
        check(before.equals(digest()), "Q4 nothing written");
        pass("Q4", "inactive staff / stale authVersion: NOT_STARTED, nothing written");

        // Q5 failure injection
        exec("CREATE TRIGGER q5_fail BEFORE INSERT ON operation_logs FOR EACH ROW BEGIN IF NEW.operation_type = 'QR_ISSUE' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'injected'; END IF; END");
        try {
            before = digest();
            var failed = creds.write(qPlan(QrCredentialRepository.Operation.ISSUE, u2, null, 1, System.currentTimeMillis(), tokens.generate()), 1);
            check(failed.outcome() == QrCredentialRepository.Outcome.ROLLED_BACK && before.equals(digest()), "Q5 rollback " + failed);
        } finally { exec("DROP TRIGGER q5_fail"); }
        pass("Q5", "audit insert failure: ROLLED_BACK, no credential left");

        // Q6 revoke; a STAFF-role member may manage QR credentials
        var q6 = qPlan(QrCredentialRepository.Operation.REVOKE, u1, a2, 2, System.currentTimeMillis(), null);
        check(q6.decision() == QrCredentialService.Decision.READY, "Q6 plan");
        var w6 = creds.write(q6, 1);
        check(w6.outcome() == QrCredentialRepository.Outcome.COMMITTED && w6.credentialId() == a2.id() && active(1) == null, "Q6 committed " + w6);
        check(scalar("SELECT COUNT(*) FROM qr_credentials WHERE id = " + a2.id() + " AND revoked_by_staff_id = 2") == 1
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type = 'QR_REVOKE' AND target_id = '" + a2.id() + "' AND actor_id = 2") == 1, "Q6 rows");
        before = digest();
        check(creds.write(qPlan(QrCredentialRepository.Operation.REVOKE, u1, a2, 1, System.currentTimeMillis(), null), 1).outcome() == QrCredentialRepository.Outcome.NOT_STARTED && before.equals(digest()), "Q6 already revoked");
        pass("Q6", "revoke by a STAFF member (allowed for QR credentials): no active credential left, audit; revoking again NOT_STARTED");

        check(violations.isEmpty(), "CATALOG " + violations);
        ev.accept("CATALOG PASS no statement outside the approved catalogs, no parameter rule violations");
    }
}
