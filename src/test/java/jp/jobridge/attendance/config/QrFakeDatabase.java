package jp.jobridge.attendance.config;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Test-only stateful stand-in for the SQL layer used by QrGuardJdbcRepository (no JDBC driver, no DB).
 * It interprets exactly the approved templates of QrJdbcSql/QrPunchSql, rolls state back when a transaction throws,
 * and lets tests inject a failure for a given template. It is NOT evidence of MariaDB locking/commit behaviour. */
final class QrFakeDatabase {
    static final class State {
        Map<String, Object> terminal = new LinkedHashMap<>(), guard = new LinkedHashMap<>(), user = new LinkedHashMap<>(),
                credential = new LinkedHashMap<>(), base = new LinkedHashMap<>(), staff = new LinkedHashMap<>();
        Long scan;
        List<Map<String, Object>> attendance = new ArrayList<>(), requests = new ArrayList<>(), logs = new ArrayList<>();
        long nextAttendanceId = 100;
        State copy() {
            State s = new State();
            s.terminal = new LinkedHashMap<>(terminal); s.guard = new LinkedHashMap<>(guard); s.user = new LinkedHashMap<>(user);
            s.credential = new LinkedHashMap<>(credential); s.base = new LinkedHashMap<>(base); s.staff = new LinkedHashMap<>(staff); s.scan = scan;
            attendance.forEach(r -> s.attendance.add(new LinkedHashMap<>(r)));
            requests.forEach(r -> s.requests.add(new LinkedHashMap<>(r)));
            logs.forEach(r -> s.logs.add(new LinkedHashMap<>(r)));
            s.nextAttendanceId = nextAttendanceId;
            return s;
        }
    }
    State state = new State();
    String failOn;                      // template that must throw when executed
    final List<String> executed = new ArrayList<>();
    final ValidatingDataSource source = mock(ValidatingDataSource.class);
    final Connection connection = mock(Connection.class);

    QrFakeDatabase() throws Exception {
        when(connection.prepareStatement(anyString())).thenAnswer(inv -> statement(inv.getArgument(0)));
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenAnswer(inv -> {
            Function<Connection, Object> work = inv.getArgument(1);
            State before = state.copy();
            try { return work.apply(connection); }
            catch (RuntimeException failure) {
                state = before; // rollback
                failure.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
                throw failure;
            }
        });
    }

    private PreparedStatement statement(String sql) throws Exception {
        var ps = mock(PreparedStatement.class);
        Object[] params = new Object[40];
        doAnswer(i -> { params[(int) i.getArgument(0) - 1] = i.getArgument(1); return null; }).when(ps).setLong(anyInt(), anyLong());
        doAnswer(i -> { params[(int) i.getArgument(0) - 1] = i.getArgument(1); return null; }).when(ps).setString(anyInt(), anyString());
        when(ps.executeQuery()).thenAnswer(i -> { executed.add(sql); return resultSet(query(sql, params)); });
        when(ps.executeUpdate()).thenAnswer(i -> {
            executed.add(sql);
            if (sql.equals(failOn)) throw new SQLException("INJECTED_FAILURE");
            return update(sql, params);
        });
        return ps;
    }

    private static ResultSet resultSet(List<Map<String, Object>> rows) throws SQLException {
        var rs = mock(ResultSet.class);
        int[] cursor = {-1};
        boolean[] wasNull = {false};
        when(rs.next()).thenAnswer(i -> ++cursor[0] < rows.size());
        when(rs.getString(anyString())).thenAnswer(i -> { Object v = rows.get(cursor[0]).get(i.<String>getArgument(0)); wasNull[0] = v == null; return v == null ? null : v.toString(); });
        when(rs.getString(1)).thenAnswer(i -> rows.get(cursor[0]).values().iterator().next().toString());
        when(rs.getLong(anyString())).thenAnswer(i -> { Object v = rows.get(cursor[0]).get(i.<String>getArgument(0)); wasNull[0] = v == null; return v == null ? 0L : ((Number) v).longValue(); });
        when(rs.getInt(anyString())).thenAnswer(i -> { Object v = rows.get(cursor[0]).get(i.<String>getArgument(0)); wasNull[0] = v == null; return v == null ? 0 : ((Number) v).intValue(); });
        when(rs.wasNull()).thenAnswer(i -> wasNull[0]);
        return rs;
    }

    private List<Map<String, Object>> query(String sql, Object[] p) {
        if (sql.equals(QrJdbcSql.TERMINAL_EXCLUSIVE) || sql.equals(QrJdbcSql.TERMINAL_SHARED)) return one(state.terminal, state.terminal.get("id").equals(p[0]));
        if (sql.equals(QrJdbcSql.GUARD_EXCLUSIVE) || sql.equals(QrJdbcSql.GUARD_SHARED)) return one(state.guard, state.guard.get("terminal_id").equals(p[0]));
        if (sql.equals(QrPunchSql.REQUEST_LOCK)) return state.requests.stream().filter(r -> r.get("request_id").equals(p[0])).toList();
        if (sql.equals(QrPunchSql.REQUEST_READ)) return state.requests.stream().filter(r -> r.get("request_id").equals(p[0])).toList();
        if (sql.equals(QrPunchSql.CREDENTIAL_BY_HASH)) return one(state.credential, state.credential.get("token_hash").equals(p[0]));
        if (sql.equals(QrPunchSql.CREDENTIAL_LOCK)) return one(state.credential, state.credential.get("id").equals(p[0]));
        if (sql.equals(QrPunchSql.USER_LOCK)) return one(state.user, state.user.get("id").equals(p[0]));
        if (sql.equals(QrPunchSql.SCAN_LOCK)) return state.scan == null ? List.of() : List.of(Map.of("user_id", p[0], "last_success_at_epoch_ms", state.scan));
        if (sql.equals(QrPunchSql.BASE_READ)) return one(state.base, !state.base.isEmpty());
        if (sql.equals(QrPunchSql.DAILY_READ)) return List.of();
        if (sql.equals(QrAdminSql.STAFF_LOCK)) return one(state.staff, state.staff.get("id").equals(p[0]));
        if (sql.equals(QrAdminSql.PENDING_RESULT))
            return state.requests.stream().filter(r -> r.get("terminal_id").equals(p[0])
                    && jp.jobridge.attendance.service.QrGuardPolicy.requestHash((String) r.get("request_id")).equals(p[1])).toList();
        if (sql.equals(QrAdminSql.ATTENDANCE_SINCE))
            return state.attendance.stream().filter(r -> r.get("terminal_id").equals(p[0]) && (long) r.get("updated_at_epoch_ms") >= (long) p[1]).toList();
        if (sql.equals(QrAdminSql.SCAN_SINCE)) return state.scan != null && state.scan >= (long) p[0] ? List.of(Map.of("user_id", 5L)) : List.of();
        if (sql.equals(QrAdminSql.ATTENDANCE_BY_ID)) return state.attendance.stream().filter(r -> r.get("id").equals(p[0])).toList();
        if (sql.equals(QrAdminSql.SCAN_BY_USER)) return state.scan == null ? List.of() : List.of(Map.of("last_success_at_epoch_ms", state.scan));
        if (sql.equals(QrAdminSql.AUDIT_AT))
            return state.logs.stream().filter(l -> l.get("op").equals(p[0]) && l.get("target").equals(p[1]) && l.get("time").equals(p[2])).toList();
        if (sql.equals(QrPunchSql.ATTENDANCE_LOCK))
            return state.attendance.stream().filter(r -> r.get("user_id").equals(p[0]) && r.get("attendance_date").equals(p[1])).toList();
        throw new IllegalStateException("UNMODELLED_QUERY " + sql);
    }
    private static List<Map<String, Object>> one(Map<String, Object> row, boolean match) { return match && !row.isEmpty() ? List.of(row) : List.of(); }

    private int update(String sql, Object[] p) throws SQLException {
        for (boolean np : new boolean[] {false, true}) for (boolean nr : new boolean[] {false, true})
            for (boolean ep : new boolean[] {false, true}) for (boolean er : new boolean[] {false, true})
                if (sql.equals(QrJdbcSql.transition(np, nr, ep, er))) return guardTransition(np, nr, ep, er, p);
        if (sql.startsWith("INSERT INTO operation_logs")) {
            var m = java.util.regex.Pattern.compile("'(QR_GUARD_[A-Z_]+)'").matcher(sql);
            if (!m.find()) throw new IllegalStateException("UNMODELLED_AUDIT " + sql);
            Object target = sql.equals(QrAdminSql.AUDIT_INITIALIZED) ? p[1] : p[2];
            state.logs.add(new HashMap<>(Map.of("op", m.group(1), "time", p[0], "target", target, "sql", sql)));
            return 1;
        }
        if (sql.equals(QrAdminSql.GUARD_INSERT_INITIAL)) {
            if (!state.guard.isEmpty()) throw new SQLException("pk_guard");
            state.guard.putAll(Map.of("terminal_id", p[0], "guard_state", "BLOCKED", "stop_reason", "INITIAL", "updated_at_epoch_ms", p[1], "version", 1L));
            return 1;
        }
        for (boolean s : new boolean[] {false, true}) for (boolean e : new boolean[] {false, true})
            if (sql.equals(QrPunchSql.attendanceInsert(s, e))) return insertAttendance(s, e, p);
        if (sql.equals(QrPunchSql.ATTENDANCE_CHECKOUT)) {
            for (var r : state.attendance) {
                if (r.get("id").equals(p[3]) && r.get("user_id").equals(p[4]) && r.get("version").equals(p[5]) && r.get("updated_at_epoch_ms").equals(p[6])
                        && (long) r.get("is_deleted") == 0 && r.get("actual_end_at_epoch_s") == null) {
                    r.put("actual_end_at_epoch_s", p[0]); r.put("end_method", "QR"); r.put("updated_by_staff_id", null); r.put("terminal_id", p[1]);
                    r.put("version", (long) p[5] + 1); r.put("updated_at_epoch_ms", p[2]);
                    return 1;
                }
            }
            return 0;
        }
        if (sql.equals(QrPunchSql.SCAN_INSERT)) { if (state.scan != null) throw new SQLException("uq_scan"); state.scan = (Long) p[1]; return 1; }
        if (sql.equals(QrPunchSql.SCAN_UPDATE)) { if (!p[2].equals(state.scan)) return 0; state.scan = (Long) p[0]; return 1; }
        if (sql.equals(QrPunchSql.REQUEST_INSERT_INVALID)) {
            if (state.requests.stream().anyMatch(r -> r.get("request_id").equals(p[0]))) throw new SQLException("pk_request");
            var r = new LinkedHashMap<String, Object>();
            r.put("request_id", p[0]); r.put("terminal_id", p[1]); r.put("request_fingerprint", p[2]); r.put("user_id", null);
            r.put("result_code", "INVALID_QR"); r.put("processed_at_epoch_ms", p[3]);
            state.requests.add(r); return 1;
        }
        if (sql.equals(QrPunchSql.REQUEST_INSERT_SUCCESS) || sql.equals(QrPunchSql.REQUEST_INSERT_REJECT)) {
            if (state.requests.stream().anyMatch(r -> r.get("request_id").equals(p[0]))) throw new SQLException("pk_request");
            var r = new LinkedHashMap<String, Object>();
            r.put("request_id", p[0]); r.put("terminal_id", p[1]); r.put("request_fingerprint", p[2]); r.put("user_id", p[3]);
            if (sql.equals(QrPunchSql.REQUEST_INSERT_SUCCESS)) {
                r.put("attendance_id", p[4]); r.put("result_code", "SUCCESS"); r.put("result_type", p[5]); r.put("actual_at_epoch_s", p[6]);
                r.put("processed_at_epoch_ms", p[7]); r.put("display_name", p[8]);
            } else { r.put("result_code", p[4]); r.put("processed_at_epoch_ms", p[5]); }
            state.requests.add(r);
            return 1;
        }
        throw new IllegalStateException("UNMODELLED_UPDATE " + sql);
    }

    private int guardTransition(boolean np, boolean nr, boolean ep, boolean er, Object[] p) {
        int i = 0;
        Object nState = p[i++], nh = null, nf = null, ns = null, nReason = null;
        if (np) { nh = p[i++]; nf = p[i++]; ns = p[i++]; }
        if (nr) nReason = p[i++];
        Object updated = p[i++], terminal = p[i++], eState = p[i++], eVersion = p[i++], eUpdated = p[i++], eh = null, ef = null, es = null, eReason = null;
        if (ep) { eh = p[i++]; ef = p[i++]; es = p[i++]; }
        if (er) eReason = p[i++];
        var g = state.guard;
        boolean match = g.get("terminal_id").equals(terminal) && g.get("guard_state").equals(eState) && g.get("version").equals(eVersion)
                && g.get("updated_at_epoch_ms").equals(eUpdated) && java.util.Objects.equals(g.get("pending_request_hash"), eh)
                && java.util.Objects.equals(g.get("pending_fingerprint"), ef) && java.util.Objects.equals(g.get("pending_since_epoch_ms"), es)
                && java.util.Objects.equals(g.get("stop_reason"), eReason);
        if (!match) return 0;
        g.put("guard_state", nState); g.put("pending_request_hash", nh); g.put("pending_fingerprint", nf); g.put("pending_since_epoch_ms", ns);
        g.put("stop_reason", nReason); g.put("updated_at_epoch_ms", updated); g.put("version", (long) g.get("version") + 1);
        return 1;
    }

    private int insertAttendance(boolean s, boolean e, Object[] p) throws SQLException {
        int i = 0;
        Object user = p[i++], date = p[i++], start = s ? p[i++] : null, end = e ? p[i++] : null, source = p[i++], actual = p[i++], terminal = p[i++],
                created = p[i++], updated = p[i++];
        if (state.attendance.stream().anyMatch(r -> r.get("user_id").equals(user) && r.get("attendance_date").equals(date) && (long) r.get("is_deleted") == 0))
            throw new SQLException("uq_attendance_active");
        var r = new LinkedHashMap<String, Object>();
        r.put("id", state.nextAttendanceId++); r.put("user_id", user); r.put("attendance_date", date); r.put("attendance_type", "ONSITE");
        r.put("scheduled_start_time", start); r.put("scheduled_end_time", end); r.put("schedule_source", source); r.put("actual_start_at_epoch_s", actual);
        r.put("actual_end_at_epoch_s", null); r.put("start_method", "QR"); r.put("end_method", null); r.put("terminal_id", terminal); r.put("is_deleted", 0L);
        r.put("version", 1L); r.put("created_at_epoch_ms", created); r.put("updated_at_epoch_ms", updated);
        state.attendance.add(r);
        return 1;
    }
}
