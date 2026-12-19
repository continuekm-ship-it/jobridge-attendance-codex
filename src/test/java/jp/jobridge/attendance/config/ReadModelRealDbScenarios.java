package jp.jobridge.attendance.config;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.model.AttendanceState;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceQueryCondition;
import jp.jobridge.attendance.service.AttendanceQueryService;
import jp.jobridge.attendance.service.AttendanceSearchCriteria;
import jp.jobridge.attendance.service.ReportCriteria;
import jp.jobridge.attendance.service.ReportQueryService;
import jp.jobridge.attendance.service.SessionService;

/** QR-IMPL13 real-DB scenarios: the real AttendanceQueryService / ReportQueryService over the JDBC read repositories.
 * Fictional data only, dedicated schema, nothing secret printed. Nothing may be written. */
final class ReadModelRealDbScenarios {
    interface Db { Connection admin() throws SQLException; Connection app() throws SQLException; }
    private final Db db;
    private final Consumer<String> ev;
    private final Map<String, List<Object>> catalog = new HashMap<>();
    private final List<String> violations = Collections.synchronizedList(new ArrayList<>());
    private final StaffPrincipal staffer = new StaffPrincipal(2, StaffRole.STAFF, 1, false);
    private final StaffPrincipal gone = new StaffPrincipal(3, StaffRole.STAFF, 1, false);
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private long u1, u2, u3;

    ReadModelRealDbScenarios(Db db, Consumer<String> ev) {
        this.db = db; this.ev = ev;
        ReadModelJdbcSql.templates().forEach((k, v) -> catalog.put(k, new ArrayList<>(v)));
    }
    private void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
    private void exec(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement()) { s.execute(sql); } }
    private long scalar(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getLong(1); } }
    private String text(String sql) throws SQLException { try (Connection c = db.admin(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { r.next(); return r.getString(1); } }
    private String digest() throws SQLException {
        return text("SELECT CONCAT_WS('/',(SELECT COUNT(*) FROM users),(SELECT COUNT(*) FROM user_status_history),(SELECT COUNT(*) FROM user_schedules),(SELECT COUNT(*) FROM daily_schedules),"
                + "(SELECT COUNT(*) FROM operation_logs),(SELECT COUNT(*) FROM attendance_history),(SELECT COALESCE(MD5(GROUP_CONCAT(CONCAT_WS('|',id,user_id,attendance_date,attendance_type,COALESCE(actual_start_at_epoch_s,''),COALESCE(actual_end_at_epoch_s,''),is_deleted,version,updated_at_epoch_ms) ORDER BY id)),'') FROM attendance))");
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

    private void user(String name, String kana, long ms, LocalDate start, int slot) throws SQLException {
        exec("INSERT INTO users (name,name_kana,enrollment_start_date,status,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ('" + name + "'," + (kana == null ? "NULL" : "'" + kana + "'") + ",'" + start + "','ACTIVE',1," + ms + "," + ms + ")");
        long id = scalar("SELECT MAX(id) FROM users");
        exec("INSERT INTO user_status_history (user_id,effective_from_date,status,enrollment_start_date,recorded_by_staff_id,recorded_at_epoch_ms) VALUES (" + id + ",'" + start + "','ACTIVE','" + start + "',1," + ms + ")");
        if (slot == 1) u1 = id; else if (slot == 2) u2 = id; else u3 = id;
    }
    private void att(long user, LocalDate d, String startHm, String endHm, boolean deleted) throws SQLException {
        long s = ZonedDateTime.of(d, LocalTime.parse(startHm), JST).toEpochSecond();
        String e = endHm == null ? "NULL" : String.valueOf(ZonedDateTime.of(d, LocalTime.parse(endHm), JST).toEpochSecond());
        long now = System.currentTimeMillis() - 1000;
        exec("INSERT INTO attendance (user_id,attendance_date,attendance_type,schedule_source,actual_start_at_epoch_s,actual_end_at_epoch_s,start_method,end_method,is_deleted,deleted_at_epoch_ms,deleted_by_staff_id,created_by_staff_id,updated_by_staff_id,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES ("
                + user + ",'" + d + "','ONSITE','UNSET'," + s + "," + e + ",'MANUAL'," + (endHm == null ? "NULL" : "'MANUAL'") + "," + (deleted ? 1 : 0) + "," + (deleted ? now : "NULL") + "," + (deleted ? 1 : "NULL") + ",1,1,1," + (now - 5000) + "," + now + ")");
    }
    void insertFixtures() throws Exception {
        check(scalar("SELECT COUNT(*) FROM users") == 0 && scalar("SELECT COUNT(*) FROM staff") == 0, "FIXTURE_TARGET_NOT_EMPTY");
        long now = System.currentTimeMillis() - 3_600_000;
        String h = "{noop}x";
        exec("INSERT INTO staff (login_id,name,password_hash,role,is_active,must_change_password,failed_login_count,auth_version,version,created_at_epoch_ms,updated_at_epoch_ms) VALUES "
                + "('r-admin','R Admin','" + h + "','ADMIN',1,0,0,1,1," + now + "," + now + "),"
                + "('r-staffer','R Staffer','" + h + "','STAFF',1,0,0,1,1," + now + "," + now + "),"
                + "('r-gone','R Gone','" + h + "','STAFF',0,0,0,1,1," + now + "," + now + ")");
        LocalDate start = LocalDate.now(JST).minusDays(90), today = LocalDate.now(JST), y = today.minusDays(1);
        user("集計架空一", "シュウケイイチ", now, start, 1); user("集計架空二", "シュウケイニ", now, start, 2); user("集計架空三", null, now, start, 3);
        att(u1, y, "09:00", "17:00", false);                 // complete
        att(u2, y, "09:10", null, false);                    // incomplete (yesterday)
        att(u1, today.minusDays(5), "09:00", null, false);   // incomplete (older)
        att(u3, y, "09:30", "10:30", true);                  // deleted row only
        att(u3, today, "09:20", null, false);                // today, end not yet due (never "past incomplete")
        ev.accept("FIXTURE PASS staff=3, users=3, attendance=5 (incl. 1 deleted, 3 without end)");
    }

    void runAll() throws Exception {
        var sessions = mock(SessionService.class);
        var status = mock(SessionStatus.class);
        when(sessions.validate(any(), any(), anyBoolean())).thenReturn(status);
        var src = source();
        var search = new AttendanceQueryService(new AttendanceQueryJdbcRepository(src), sessions, Clock.systemUTC());
        var reports = new ReportQueryService(new ReportJdbcRepository(src), sessions, Clock.systemUTC());
        LocalDate today = LocalDate.now(JST), y = today.minusDays(1);
        String before = digest();

        // Q1 single day: every relevant user, counts present
        var day = search.search(null, staffer, AttendanceQueryCondition.day(y, 1));
        check(day.status() == Status.READY && day.dayCounts() != null && day.total() >= 3, "Q1 day " + day.status() + " " + day.total());
        check(day.rows().stream().anyMatch(r -> r.userId() == u2 && r.state() == AttendanceState.END_MISSING), "Q1 end-missing row");
        check(day.rows().stream().anyMatch(r -> r.userId() == u3 && r.attendanceId() == null), "Q1 user without active row is present (deleted row is not an attendance)");
        pass("Q1", "single-day search lists every relevant user (with/without attendance), day counts present, deleted row is not an attendance");

        // Q2 range: only user/dates with an active attendance, newest first, name filter
        var range = search.search(null, staffer, AttendanceQueryCondition.normal(new AttendanceSearchCriteria(today.minusDays(10), today, null, null), null, null, null,
                AttendanceQueryCondition.MetricFilter.ANY, AttendanceQueryCondition.MetricFilter.ANY, 1));
        check(range.status() == Status.READY && range.total() == 4 && range.dayCounts() == null && range.rows().stream().allMatch(r -> r.attendanceId() != null), "Q2 range " + range.status() + " " + range.total());
        for (int i = 1; i < range.rows().size(); i++) check(!range.rows().get(i - 1).date().isBefore(range.rows().get(i).date()), "Q2 order");
        var byName = search.search(null, staffer, AttendanceQueryCondition.normal(new AttendanceSearchCriteria(today.minusDays(10), today, "架空二", null), null, null, null,
                AttendanceQueryCondition.MetricFilter.ANY, AttendanceQueryCondition.MetricFilter.ANY, 1));
        check(byName.total() == 1 && byName.rows().get(0).userId() == u2, "Q2 name filter");
        var byUser = search.search(null, staffer, AttendanceQueryCondition.normal(new AttendanceSearchCriteria(today.minusDays(10), today, null, null), u1, null, null,
                AttendanceQueryCondition.MetricFilter.ANY, AttendanceQueryCondition.MetricFilter.ANY, 1));
        check(byUser.total() == 2 && byUser.rows().stream().allMatch(r -> r.userId() == u1), "Q2 user filter");
        pass("Q2", "range search: only days with an active row, date DESC order, name and user filters");

        // Q3 incomplete (all past dates, irrespective of the window) and dashboard
        var inc = search.findIncomplete(null, staffer, null, 1);
        check(inc.status() == Status.READY && inc.total() == 2 && inc.rows().stream().allMatch(r -> r.state() == AttendanceState.END_MISSING), "Q3 incomplete " + inc.status() + " " + inc.total());
        var incUser = search.findIncomplete(null, staffer, u2, 1);
        check(incUser.total() == 1 && incUser.rows().get(0).userId() == u2, "Q3 incomplete by user");
        var dash = search.getDashboard(null, staffer);
        check(dash.status() == Status.READY && dash.counts() != null && dash.pastIncompleteCount() == 2L, "Q3 dashboard " + dash.status() + " " + dash.pastIncompleteCount());
        pass("Q3", "incomplete list (today excluded) and dashboard: same-snapshot day counts + all-past incomplete count");

        // Q4 reports
        var monthly = reports.getPeriodReport(null, staffer, new ReportCriteria(today.minusDays(10), today, null));
        check(monthly.status() == Status.READY && monthly.users().size() == 3 && monthly.dailyRows().isEmpty(), "Q4 period " + monthly.status());
        var single = reports.getPeriodReport(null, staffer, new ReportCriteria(today.minusDays(10), today, u1));
        check(single.status() == Status.READY && single.users().size() == 1 && single.dailyRows().size() == 11, "Q4 individual " + single.status());
        var one = reports.getPeriodReport(null, staffer, new ReportCriteria(y, y, null));
        check(one.status() == Status.READY && one.dayCounts() != null, "Q4 single-day report");
        check(reports.getPeriodReport(null, staffer, new ReportCriteria(y, y, 99999L)).status() == Status.INPUT_INVALID, "Q4 unknown user");
        pass("Q4", "period / individual (daily rows) / single-day (counts) reports; unknown user is INPUT_INVALID");

        // Q5 authorization comes from the stored row
        check(search.search(null, gone, AttendanceQueryCondition.day(y, 1)).status() == Status.DENIED, "Q5 inactive search");
        check(search.getDashboard(null, gone).status() == Status.DENIED, "Q5 inactive dashboard");
        check(reports.getPeriodReport(null, gone, new ReportCriteria(y, y, null)).status() == Status.DENIED, "Q5 inactive report");
        pass("Q5", "inactive staff is denied for search, dashboard and report");

        // Q6 nothing written, ever
        check(before.equals(digest()), "Q6 data changed");
        check(violations.isEmpty(), "CATALOG " + violations);
        pass("Q6", "no table changed (users, history, schedules, attendance, history, operation log)");
        ev.accept("CATALOG PASS no statement outside the approved read-model catalog, no parameter rule violations");
    }
}
