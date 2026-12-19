package jp.jobridge.attendance.config;

import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository.*;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.Result;
import jp.jobridge.attendance.service.operations.OperationsService;
import jp.jobridge.attendance.service.operations.SettingsPolicy.Key;

/** QR-IMPL14 real-DB scenarios for the settings and operations-read JDBC repositories (fictional rows only, dedicated schema, nothing secret printed).
 * Every statement and bound parameter is checked against the operations SQL catalog. */
final class OperationsRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final StaffPrincipal admin = new StaffPrincipal(1, StaffRole.ADMIN, 1, false);
    private final StaffPrincipal staffer = new StaffPrincipal(2, StaffRole.STAFF, 1, false);
    private final StaffPrincipal gone = new StaffPrincipal(3, StaffRole.STAFF, 1, false);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");

    OperationsRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        OperationsJdbcSql.templates().forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    private String digest() throws SQLException {
        return text("SELECT CONCAT_WS('/',(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',`key`,`value`,version,updated_by_staff_id,updated_at_epoch_ms) ORDER BY `key`)),'') FROM settings),"
                + "(SELECT COUNT(*) FROM operation_logs),(SELECT COUNT(*) FROM backup_history))");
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
        check(scalar("SELECT COUNT(*) FROM staff") == 0 && scalar("SELECT COUNT(*) FROM settings") == 0 && scalar("SELECT COUNT(*) FROM operation_logs") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        long now = System.currentTimeMillis() - 3_600_000;
        String h = "{noop}x";
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('o-admin','O Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('o-staffer','O Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + "),"
                + "('o-gone','O Gone','" + h + "','STAFF',0,0,0,1,1," + now + "," + now + ")");
        ev.accept("FIXTURE PASS staff=3 (ADMIN, STAFF, inactive STAFF), settings=0, operation_logs=0, backup_history=0");
    }
    private void seedSetting(String value) throws SQLException {
        exec("INSERT INTO settings (`key`,`value`,updated_by_staff_id,version,updated_at_epoch_ms) VALUES ('NOTIFICATION_SOUND','" + value + "',1,1," + (System.currentTimeMillis() - 1000) + ")");
    }
    private SettingsRepository.Update upd(boolean on, long version, StaffPrincipal who) { return new SettingsRepository.Update(Key.NOTIFICATION_SOUND, on, version, who, Instant.now()); }
    private void log(long at, String actorType, Long actorId, String op, String target, String targetId, String result, String details) throws SQLException {
        exec("INSERT INTO operation_logs (operated_at_epoch_ms,actor_type,actor_id,operation_type,target_type,target_id,result,reason_code,source_address,details) VALUES ("
                + at + ",'" + actorType + "'," + actorId + ",'" + op + "'," + (target == null ? "NULL" : "'" + target + "'") + "," + (targetId == null ? "NULL" : "'" + targetId + "'")
                + ",'" + result + "',NULL,'10.9.8.7'," + (details == null ? "NULL" : "'" + details + "'") + ")");
    }
    private static long ms(LocalDate d, int h, int m, int s, int milli) { return d.atTime(h, m, s, milli * 1_000_000).atZone(JST).toInstant().toEpochMilli(); }

    void runAll() throws Exception {
        var src = source();
        var reads = new OperationsReadJdbcRepository(src, null);
        var readsTrusted = new OperationsReadJdbcRepository(src, Instant::now);
        var writes = new SettingsJdbcRepository(src, Clock.systemUTC());

        // O1 settings read
        check(reads.settings(admin, Instant.now()).state() == State.UNAVAILABLE, "O1 absent row must be UNAVAILABLE (never defaulted)");
        check(scalar("SELECT COUNT(*) FROM settings") == 0, "O1 nothing initialized");
        seedSetting("false");
        var s1 = reads.settings(admin, Instant.now());
        check(s1.state() == State.READY && !s1.data().soundEnabled() && s1.data().version() == 1 && s1.data().trustedAt() == null, "O1 read");
        var s2 = readsTrusted.settings(admin, Instant.now());
        check(s2.state() == State.READY && s2.data().trustedAt() != null, "O1 trusted");
        check(reads.settings(staffer, Instant.now()).state() == State.DENIED && reads.settings(gone, Instant.now()).state() == State.DENIED
                && reads.settings(new StaffPrincipal(1, StaffRole.ADMIN, 2, false), Instant.now()).state() == State.DENIED, "O1 denied");
        exec("UPDATE settings SET `value`='maybe'");
        check(reads.settings(admin, Instant.now()).state() == State.UNAVAILABLE, "O1 malformed value");
        exec("UPDATE settings SET `value`='false'");
        pass("O1", "settings read: absent row UNAVAILABLE (nothing created), value/version, trustedAt only from the injected source, non-admin / inactive / stale authVersion DENIED, malformed value UNAVAILABLE");

        // O2 change: success, conflict, denied, absent, malformed
        var ok = writes.change(upd(true, 1, admin));
        check(ok == SettingsRepository.Outcome.COMMITTED && text("SELECT CONCAT(`value`,'/',version,'/',updated_by_staff_id) FROM settings").equals("true/2/1")
                && scalar("SELECT COUNT(*) FROM operation_logs WHERE operation_type='SETTINGS_CHANGE' AND target_type='SETTINGS' AND target_id IS NULL AND result='SUCCESS' AND actor_type='STAFF' AND actor_id=1") == 1
                && text("SELECT details FROM operation_logs").equals("key=NOTIFICATION_SOUND,before=false,after=true,version=2"), "O2 commit " + ok);
        String before = digest();
        check(writes.change(upd(false, 1, admin)) == SettingsRepository.Outcome.CONFLICT && before.equals(digest()), "O2 stale version");
        check(writes.change(upd(false, 2, staffer)) == SettingsRepository.Outcome.DENIED && writes.change(upd(false, 2, gone)) == SettingsRepository.Outcome.DENIED
                && before.equals(digest()), "O2 denied");
        check(writes.change(upd(false, 0, admin)) == SettingsRepository.Outcome.NOT_STARTED && before.equals(digest()), "O2 invalid version");
        exec("DELETE FROM settings");
        String empty = digest();
        check(writes.change(upd(true, 1, admin)) == SettingsRepository.Outcome.ROLLED_BACK && scalar("SELECT COUNT(*) FROM settings") == 0 && empty.equals(digest()), "O2 absent row is not initialized");
        seedSetting("maybe");
        before = digest();
        check(writes.change(upd(true, 1, admin)) == SettingsRepository.Outcome.ROLLED_BACK && before.equals(digest()), "O2 malformed stored value");
        exec("UPDATE settings SET `value`='false'");
        pass("O2", "settings change: version+1 with value/actor/audit(boolean before/after only) in one commit; stale version CONFLICT; non-admin/inactive DENIED; invalid input NOT_STARTED; absent row never created; malformed row rolled back");

        // O3 concurrency
        before = digest();
        var pool = Executors.newFixedThreadPool(2); var gate = new CountDownLatch(1); var fs = new ArrayList<Future<SettingsRepository.Outcome>>();
        for (int i = 0; i < 2; i++) { boolean on = i == 0; fs.add(pool.submit(() -> { gate.await(); return writes.change(upd(on, 1, admin)); })); }
        gate.countDown();
        var outcomes = new ArrayList<String>(); for (var f : fs) outcomes.add(f.get(20, TimeUnit.SECONDS).name()); pool.shutdown(); Collections.sort(outcomes);
        check(outcomes.equals(List.of("COMMITTED", "CONFLICT")) && scalar("SELECT version FROM settings") == 2, "O3 " + outcomes);
        pass("O3", "concurrent same-version changes: exactly one COMMITTED, one CONFLICT, version advanced once");

        // O4 audit failure rolls back
        before = digest();
        long v = scalar("SELECT version FROM settings");
        exec("CREATE TRIGGER trg_o4 BEFORE INSERT ON operation_logs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='o4'");
        var failed = writes.change(upd(true, v, admin));
        exec("DROP TRIGGER trg_o4");
        check(failed == SettingsRepository.Outcome.ROLLED_BACK && before.equals(digest()), "O4 " + failed);
        pass("O4", "an audit-write failure rolls back the settings change (ROLLED_BACK, nothing changed)");

        // O5 audit read
        LocalDate d = LocalDate.now(JST).minusDays(3), e = d.minusDays(5), f = e.minusDays(5);
        log(ms(d, 0, 0, 0, 0), "STAFF", 1L, "STAFF_CREATE", "STAFF", "7", "SUCCESS", "SECRET-DETAIL-A");          // boundary: included
        log(ms(d, 10, 0, 0, 0), "SYSTEM", null, "LOGIN", null, null, "FAILURE", "UNKNOWN_LOGIN");
        log(ms(d, 11, 0, 0, 0), "SYSTEM", null, "QR_GUARD_INITIALIZED", "TERMINAL", "4", "SUCCESS", null);
        log(ms(d, 12, 0, 0, 0), "TERMINAL", 4L, "QR_STOP", "TERMINAL", "4", "FAILURE", null);
        log(ms(d, 13, 0, 0, 0), "STAFF", 1L, "USER_UPDATE", "USER", "abc", "SUCCESS", null);
        log(ms(d, 14, 0, 0, 0), "STAFF", 1L, "WEIRD_OPERATION", "OTHER", "9", "SUCCESS", "SECRET-DETAIL-B");
        log(ms(d, 15, 0, 0, 0), "ANON", null, "LOGIN", null, null, "FAILURE", null);                               // actor not representable: excluded by SQL
        log(ms(d, 23, 59, 59, 999), "STAFF", 1L, "ATTENDANCE_CREATE", "ATTENDANCE", "12", "SUCCESS", null);       // boundary: included
        log(ms(d.plusDays(1), 0, 0, 0, 0), "STAFF", 1L, "STAFF_RENAME", "STAFF", "7", "SUCCESS", null);           // next day: excluded
        log(ms(d.minusDays(1), 23, 59, 59, 999), "STAFF", 1L, "STAFF_RENAME", "STAFF", "7", "SUCCESS", null);     // previous day: excluded
        var all = reads.audit(admin, new AuditQuery(d, d, null, null), Instant.now());
        check(all.state() == State.READY && all.data().rows().size() == 7 && !all.data().more(), "O5 day size " + all.data().rows().size());
        var rows = all.data().rows();
        for (int i = 1; i < rows.size(); i++) check(!rows.get(i).at().isAfter(rows.get(i - 1).at()), "O5 order");
        check(rows.get(0).kind() == AuditKind.ATTENDANCE && rows.get(0).targetId() == 12L && rows.get(6).kind() == AuditKind.STAFF && rows.get(6).targetId() == 7L, "O5 first/last");
        check(rows.stream().anyMatch(r -> r.kind() == AuditKind.AUTHENTICATION && r.result() == Result.FAILURE) && rows.stream().anyMatch(r -> r.kind() == AuditKind.QR)
                && rows.stream().anyMatch(r -> r.kind() == AuditKind.USER && r.targetId() == null) && rows.stream().anyMatch(r -> r.kind() == AuditKind.OTHER_REDACTED), "O5 mapping");
        check(rows.stream().noneMatch(r -> r.toString().contains("SECRET")), "O5 no free text");
        check(reads.audit(admin, new AuditQuery(d, d, AuditKind.QR, null), Instant.now()).data().rows().size() == 2
                && reads.audit(admin, new AuditQuery(d, d, null, Result.FAILURE), Instant.now()).data().rows().size() == 2
                && reads.audit(admin, new AuditQuery(d, d, AuditKind.QR, Result.FAILURE), Instant.now()).data().rows().size() == 1, "O5 filters");
        check(reads.audit(staffer, new AuditQuery(d, d, null, null), Instant.now()).state() == State.DENIED && reads.audit(gone, new AuditQuery(d, d, null, null), Instant.now()).state() == State.DENIED, "O5 denied");
        // 101 rows of one kind: first page 100 + more; exactly 100: no more
        for (int i = 0; i < 101; i++) log(ms(e, 9, 0, 0, i), "STAFF", 1L, "USER_UPDATE", "USER", Integer.toString(100 + i), "SUCCESS", null);
        for (int i = 0; i < 5; i++) log(ms(e, 8, 0, 0, i), "STAFF", 1L, "STAFF_RENAME", "STAFF", "7", "SUCCESS", null);
        var page = reads.audit(admin, new AuditQuery(e, e, AuditKind.USER, null), Instant.now()).data();
        check(page.rows().size() == 100 && page.more() && page.rows().get(0).at().toEpochMilli() % 1000 == 100, "O5 limit " + page.rows().size());
        var staffPage = reads.audit(admin, new AuditQuery(e, e, AuditKind.STAFF, null), Instant.now()).data();
        check(staffPage.rows().size() == 5 && !staffPage.more(), "O5 kind filter beyond the first page");
        for (int i = 0; i < 100; i++) log(ms(f, 9, 0, 0, i), "STAFF", 1L, "USER_UPDATE", "USER", Integer.toString(100 + i), "SUCCESS", null);
        var exact = reads.audit(admin, new AuditQuery(f, f, null, null), Instant.now()).data();
        check(exact.rows().size() == 100 && !exact.more(), "O5 exactly 100");
        pass("O5", "operation-log read: JST day boundaries, newest first, fixed categories (unknown -> OTHER_REDACTED, bad target id -> none), no free text, unrepresentable actor excluded, kind/result filters, limit 100 + more, admin only");

        // O6 backups
        long t = System.currentTimeMillis() - 600_000;
        exec("INSERT INTO backup_history (execution_type,executed_by_staff_id,started_at_epoch_ms,finished_at_epoch_ms,file_name,file_size,file_hash,result,integrity_result,error_code) VALUES "
                + "('AUTO',NULL," + (t - 3000) + "," + (t - 2000) + ",'secret-name.bin',10,'" + "a".repeat(64) + "','SUCCESS','OK',NULL),"
                + "('MANUAL',2," + (t - 1000) + "," + (t - 500) + ",NULL,NULL,NULL,'FAILURE',NULL,'E1'),"
                + "('MANUAL',1," + t + ",NULL,NULL,NULL,NULL,'RUNNING',NULL,NULL)");
        var b = reads.backups(staffer, Instant.now());
        check(b.state() == State.READY && b.data().rows().size() == 3 && !b.data().more() && b.data().rows().get(0).result() == HistoryResult.RUNNING
                && b.data().rows().get(0).finishedAt() == null && b.data().rows().get(2).mode() == Mode.AUTO && b.data().rows().get(2).staffId() == null
                && b.data().rows().stream().noneMatch(r -> r.storageVerified() || r.restoreVerified())
                && b.data().startup() == null && b.data().verifiedRecoveryPoint() == null && !b.data().trustedMeasurement(), "O6 rows");
        check(reads.backups(gone, Instant.now()).state() == State.DENIED, "O6 denied");
        for (int i = 0; i < 97; i++) exec("INSERT INTO backup_history (execution_type,executed_by_staff_id,started_at_epoch_ms,finished_at_epoch_ms,result) VALUES ('AUTO',NULL," + (t - 100_000 - i) + "," + (t - 99_000 - i) + ",'SUCCESS')");
        var hundred = reads.backups(admin, Instant.now()).data();
        check(hundred.rows().size() == 100 && !hundred.more(), "O6 exactly 100");
        exec("INSERT INTO backup_history (execution_type,executed_by_staff_id,started_at_epoch_ms,finished_at_epoch_ms,result) VALUES ('AUTO',NULL," + (t - 300_000) + "," + (t - 299_000) + ",'SUCCESS')");
        var over = reads.backups(admin, Instant.now()).data();
        check(over.rows().size() == 100 && over.more(), "O6 more");
        exec("INSERT INTO backup_history (execution_type,executed_by_staff_id,started_at_epoch_ms,finished_at_epoch_ms,result) VALUES ('MANUAL',NULL," + (t + 5000) + "," + (t + 6000) + ",'SUCCESS')");
        check(reads.backups(admin, Instant.now()).state() == State.UNAVAILABLE, "O6 inconsistent row fails closed");
        exec("DELETE FROM backup_history WHERE execution_type='MANUAL' AND executed_by_staff_id IS NULL");
        pass("O6", "backup history read: rows without file name/hash, storage/restore never verified, no startup evidence (fail closed), limit 100 + more, inconsistent row UNAVAILABLE, inactive DENIED");

        // O7 through the real OperationsService
        var sessions = mock(SessionService.class);
        var status = mock(SessionStatus.class);
        when(sessions.validate(any(), any(), anyBoolean())).thenReturn(status);
        var svc = new OperationsService(readsTrusted, writes, sessions, Clock.systemUTC());
        var view = svc.getSettings(null, admin);
        check(view.status() == OperationsService.Status.READY && view.data().changeAvailable(), "O7 settings " + view.status());
        long ver = view.data().version();
        check(svc.changeSetting(null, admin, "NOTIFICATION_SOUND", "false", ver + 5) == OperationsService.Status.CONFLICT, "O7 conflict");
        boolean target = !view.data().soundEnabled();
        check(svc.changeSetting(null, admin, "NOTIFICATION_SOUND", Boolean.toString(target), ver) == OperationsService.Status.READY
                && svc.getSettings(null, admin).data().version() == ver + 1 && svc.getSettings(null, admin).data().soundEnabled() == target, "O7 change");
        check(svc.getSettings(null, staffer).status() == OperationsService.Status.DENIED, "O7 staffer settings denied");
        var noTrust = new OperationsService(reads, writes, sessions, Clock.systemUTC());
        check(noTrust.getSettings(null, admin).data().changeAvailable() == false && noTrust.changeSetting(null, admin, "NOTIFICATION_SOUND", "true", ver + 1) == OperationsService.Status.UNAVAILABLE, "O7 no trusted time: change not offered");
        var audit = svc.audit(null, admin, new AuditQuery(LocalDate.now(JST), LocalDate.now(JST), AuditKind.SETTINGS, Result.SUCCESS));
        check(audit.status() == OperationsService.Status.READY && !audit.data().rows().isEmpty(), "O7 audit view " + audit.status());
        var bv = svc.backups(null, staffer);
        check(bv.status() == OperationsService.Status.READY && !bv.data().normalCandidate() && !bv.data().stateVerified() && bv.data().verifiedRecoveryPoint() == null, "O7 backups " + bv.status());
        check(svc.manualBackup(null, admin) == OperationsService.Status.UNAVAILABLE, "O7 manual backup stays closed");
        pass("O7", "real OperationsService on the JDBC adapters: settings view/change (conflict, no change without trusted time), audit view, backup view (unverified), manual backup stays closed");

        check(violations.isEmpty(), "CATALOG " + violations);
        ev.accept("CATALOG PASS no statement outside the approved operations catalog, no parameter rule violations");
    }
}
