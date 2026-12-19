package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.BaseSchedule;
import jp.jobridge.attendance.model.DailySchedule;
import jp.jobridge.attendance.model.RegistrationMethod;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;

/** QR-IMPL13: bulk loaders shared by the read-only attendance search/dashboard and report repositories. Package-private, unwired. */
final class ReadModelJdbc {
    private ReadModelJdbc() {}
    @FunctionalInterface interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    static IllegalStateException rejected() { return new IllegalStateException("READ_MODEL_JDBC_OPERATION_REJECTED"); }
    static <T> List<T> query(Connection c, String sql, Binder bind, Mapper<T> mapper) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind.bind(ps);
            try (ResultSet rs = ps.executeQuery()) { var rows = new ArrayList<T>(); while (rs.next()) rows.add(mapper.map(rs)); return rows; }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    static long requiredLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v; }
    static Long optionalLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); return rs.wasNull() ? null : v; }
    static LocalTime time(ResultSet rs, String column) throws SQLException { String v = rs.getString(column); return v == null ? null : LocalTime.parse(v); }
    static LocalDate date(String v) { return v == null ? null : LocalDate.parse(v); }

    /** Re-authorizes the stored staff row inside the same snapshot (first statement of the transaction). */
    static boolean authorized(Connection c, StaffPrincipal actor, Permission permission) {
        var rows = query(c, ReadModelJdbcSql.STAFF_READ, ps -> ps.setLong(1, actor.staffId()), rs -> {
            boolean ok = requiredLong(rs, "id") == actor.staffId() && rs.getInt("is_active") == 1
                    && requiredLong(rs, "auth_version") == actor.authVersion() && rs.getInt("must_change_password") == 0;
            StaffRole role = StaffRole.valueOf(rs.getString("role"));
            return ok && role == actor.role() && new AuthorizationPolicy().isAllowed(ActorType.STAFF, role, false, permission);
        });
        return rows.size() == 1 && rows.get(0);
    }
    static boolean validActor(StaffPrincipal a) { return a != null && a.staffId() > 0 && a.authVersion() > 0; }

    /** Users (by id order) and their complete history / schedule evidence. Lists are grouped by user, never "empty because a read failed". */
    record Evidence(Map<Long, User> users, Map<Long, List<UserStatusHistory>> histories, Map<Long, List<BaseSchedule>> bases, Map<Long, List<DailySchedule>> dailies) {
        List<UserStatusHistory> h(long id) { return histories.getOrDefault(id, List.of()); }
        List<BaseSchedule> b(long id) { return bases.getOrDefault(id, List.of()); }
        List<DailySchedule> d(long id) { return dailies.getOrDefault(id, List.of()); }
    }
    private static Binder user(Long id) { return ps -> { if (id != null) ps.setLong(1, id); }; }
    static Evidence evidence(Connection c, Long userId) {
        boolean byUser = userId != null;
        Map<Long, User> users = new LinkedHashMap<>();
        for (User u : query(c, ReadModelJdbcSql.users(byUser), user(userId), rs -> new User(requiredLong(rs, "id"), rs.getString("name"), rs.getString("name_kana"),
                LocalDate.parse(rs.getString("enrollment_start_date")), date(rs.getString("enrollment_end_date")), UserStatus.valueOf(rs.getString("status")),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")))) {
            if (users.put(u.id(), u) != null) throw rejected();
        }
        Map<Long, List<UserStatusHistory>> h = new HashMap<>();
        for (var x : query(c, ReadModelJdbcSql.histories(byUser), user(userId), rs -> new UserStatusHistory(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("effective_from_date")), UserStatus.valueOf(rs.getString("status")), LocalDate.parse(rs.getString("enrollment_start_date")),
                date(rs.getString("enrollment_end_date")), requiredLong(rs, "recorded_by_staff_id"), requiredLong(rs, "recorded_at_epoch_ms")))) {
            if (!users.containsKey(x.userId())) throw rejected();
            h.computeIfAbsent(x.userId(), k -> new ArrayList<>()).add(x);
        }
        Map<Long, List<BaseSchedule>> b = new HashMap<>();
        for (var x : query(c, ReadModelJdbcSql.bases(byUser), user(userId), rs -> new BaseSchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("effective_from_date")), time(rs, "start_time"), time(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")))) {
            if (!users.containsKey(x.userId())) throw rejected();
            b.computeIfAbsent(x.userId(), k -> new ArrayList<>()).add(x);
        }
        Map<Long, List<DailySchedule>> d = new HashMap<>();
        for (var x : query(c, ReadModelJdbcSql.dailies(byUser), user(userId), rs -> new DailySchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("schedule_date")), time(rs, "start_time"), time(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")))) {
            if (!users.containsKey(x.userId())) throw rejected();
            d.computeIfAbsent(x.userId(), k -> new ArrayList<>()).add(x);
        }
        return new Evidence(users, h, b, d);
    }

    static Attendance attendance(ResultSet rs) throws SQLException {
        int deleted = rs.getInt("is_deleted");
        if (rs.wasNull() || (deleted != 0 && deleted != 1)) throw rejected();
        String start = rs.getString("start_method"), end = rs.getString("end_method");
        return new Attendance(requiredLong(rs, "id"), requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("attendance_date")),
                AttendanceType.valueOf(rs.getString("attendance_type")), time(rs, "scheduled_start_time"), time(rs, "scheduled_end_time"),
                Attendance.Source.valueOf(rs.getString("schedule_source")), optionalLong(rs, "actual_start_at_epoch_s"), optionalLong(rs, "actual_end_at_epoch_s"),
                rs.getString("contact_status"), start == null ? null : RegistrationMethod.valueOf(start), end == null ? null : RegistrationMethod.valueOf(end),
                rs.getString("note"), optionalLong(rs, "created_by_staff_id"), optionalLong(rs, "updated_by_staff_id"), optionalLong(rs, "terminal_id"),
                deleted == 1, optionalLong(rs, "deleted_at_epoch_ms"), optionalLong(rs, "deleted_by_staff_id"), requiredLong(rs, "version"),
                requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
    }
    static List<Attendance> range(Connection c, LocalDate from, LocalDate to, Long userId) {
        boolean byUser = userId != null;
        return query(c, ReadModelJdbcSql.range(byUser), ps -> { ps.setString(1, from.toString()); ps.setString(2, to.toString()); if (byUser) ps.setLong(3, userId); },
                ReadModelJdbc::attendance);
    }
    /** (user, date) -> all rows of that day (active and deleted); also rejects two active rows on one day. */
    record Day(long userId, LocalDate date) {}
    static Map<Day, List<Attendance>> byDay(List<Attendance> rows) {
        Map<Day, List<Attendance>> out = new TreeMap<>(Comparator.comparingLong(Day::userId).thenComparing(Day::date));
        for (Attendance a : rows) {
            var list = out.computeIfAbsent(new Day(a.userId(), a.attendanceDate()), k -> new ArrayList<>());
            if (!a.isDeleted() && list.stream().anyMatch(x -> !x.isDeleted())) throw rejected();
            list.add(a);
        }
        return out;
    }
}
