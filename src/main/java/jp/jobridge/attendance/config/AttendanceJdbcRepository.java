package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import jp.jobridge.attendance.dto.AttendanceManagementResult;
import jp.jobridge.attendance.dto.AttendanceManagementResult.History;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.model.AttendanceType;
import jp.jobridge.attendance.model.BaseSchedule;
import jp.jobridge.attendance.model.DailySchedule;
import jp.jobridge.attendance.model.RegistrationMethod;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.repository.AttendanceRepository;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceChangePolicy;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Command;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Operation;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Plan;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Snapshot;

/** QR-IMPL12 (slice 3): JDBC implementation candidate of {@link AttendanceRepository} (manual register/correct/delete/restore,
 * detail, history, day list). Unwired. Lock order of the writer: staff -> user -> status history -> schedules (shared) -> the user's day rows.
 * Attendance rows are only inserted or updated (soft delete); history is append-only; QR columns and terminal_id are never written here. */
final class AttendanceJdbcRepository implements AttendanceRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    AttendanceJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private static IllegalStateException rejected() { return new IllegalStateException("ATTENDANCE_JDBC_OPERATION_REJECTED"); }
    private static <T> List<T> query(Connection c, String sql, Binder bind, Mapper<T> mapper) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind.bind(ps);
            try (ResultSet rs = ps.executeQuery()) { var rows = new ArrayList<T>(); while (rs.next()) rows.add(mapper.map(rs)); return rows; }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static void update(Connection c, String sql, Object... values) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] instanceof Long l) ps.setLong(i + 1, l); else if (values[i] instanceof String s) ps.setString(i + 1, s); else throw rejected();
            }
            if (ps.executeUpdate() != 1) throw rejected();
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static Binder args(Object... values) {
        return ps -> { for (int i = 0; i < values.length; i++) { if (values[i] instanceof Long l) ps.setLong(i + 1, l); else ps.setString(i + 1, (String) values[i]); } };
    }
    private static long requiredLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v; }
    private static Long optionalLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); return rs.wasNull() ? null : v; }
    private static LocalTime time(ResultSet rs, String column) throws SQLException { String v = rs.getString(column); return v == null ? null : LocalTime.parse(v); }
    private static LocalDate date(String v) { return v == null ? null : LocalDate.parse(v); }
    private static boolean validTime(Instant t) { try { return t != null && t.toEpochMilli() >= 0; } catch (ArithmeticException invalid) { return false; } }
    private static boolean validActor(StaffPrincipal a) { return a != null && a.staffId() > 0 && a.authVersion() > 0; }

    /** Re-authorizes the stored staff row for every permission given (all must hold). */
    private boolean authorized(Connection c, StaffPrincipal actor, boolean lock, Permission... permissions) {
        var rows = query(c, lock ? AttendanceJdbcSql.STAFF_LOCK : AttendanceJdbcSql.STAFF_READ, args(actor.staffId()), rs -> {
            boolean ok = requiredLong(rs, "id") == actor.staffId() && rs.getInt("is_active") == 1
                    && requiredLong(rs, "auth_version") == actor.authVersion() && rs.getInt("must_change_password") == 0;
            StaffRole role = StaffRole.valueOf(rs.getString("role"));
            if (!ok || role != actor.role()) return false;
            for (Permission p : permissions) if (!authorization.isAllowed(ActorType.STAFF, role, false, p)) return false;
            return true;
        });
        return rows.size() == 1 && rows.get(0);
    }

    private static Attendance mapRow(ResultSet rs) throws SQLException {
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
    private static User mapUser(ResultSet rs) throws SQLException {
        return new User(requiredLong(rs, "id"), rs.getString("name"), rs.getString("name_kana"), LocalDate.parse(rs.getString("enrollment_start_date")),
                date(rs.getString("enrollment_end_date")), UserStatus.valueOf(rs.getString("status")), requiredLong(rs, "version"),
                requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
    }

    private Snapshot snapshot(Connection c, long userId, LocalDate day, boolean lock) {
        var users = query(c, lock ? AttendanceJdbcSql.USER_LOCK : AttendanceJdbcSql.USER_READ, args(userId), AttendanceJdbcRepository::mapUser);
        if (users.isEmpty()) return null;
        if (users.size() != 1 || users.get(0).id() != userId) throw rejected();
        var histories = query(c, lock ? AttendanceJdbcSql.HISTORIES_LOCK : AttendanceJdbcSql.HISTORIES, args(userId), rs -> new UserStatusHistory(requiredLong(rs, "id"),
                requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("effective_from_date")), UserStatus.valueOf(rs.getString("status")),
                LocalDate.parse(rs.getString("enrollment_start_date")), date(rs.getString("enrollment_end_date")), requiredLong(rs, "recorded_by_staff_id"),
                requiredLong(rs, "recorded_at_epoch_ms")));
        var bases = query(c, lock ? AttendanceJdbcSql.BASES_LOCK : AttendanceJdbcSql.BASES, args(userId), rs -> new BaseSchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("effective_from_date")), time(rs, "start_time"), time(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")));
        var dailies = query(c, lock ? AttendanceJdbcSql.DAILIES_LOCK : AttendanceJdbcSql.DAILIES, args(userId), rs -> new DailySchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("schedule_date")), time(rs, "start_time"), time(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")));
        var rows = query(c, lock ? AttendanceJdbcSql.DAY_LOCK : AttendanceJdbcSql.DAY, args(userId, day.toString()), AttendanceJdbcRepository::mapRow);
        return new Snapshot(users.get(0), histories, bases, dailies, rows);
    }

    @Override public Read read(StaffPrincipal actor, Command command, Instant requested) {
        if (!validActor(actor) || !AttendanceChangePolicy.validCommand(command) || !validTime(requested)) return new Read(Status.INPUT_INVALID, null);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!authorized(c, actor, false, AttendanceChangePolicy.permission(command.operation()))) return new Read(Status.DENIED, null);
                Snapshot s = snapshot(c, command.userId(), command.date(), false);
                return s == null ? new Read(Status.NOT_FOUND, null) : new Read(Status.READY, s);
            });
        } catch (SQLException | RuntimeException failure) { return new Read(Status.UNAVAILABLE, null); }
    }

    @Override public RowRead detail(StaffPrincipal actor, long id, Instant requested) {
        if (!validActor(actor) || id <= 0 || !validTime(requested)) return new RowRead(Status.INPUT_INVALID, null);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!authorized(c, actor, false, Permission.VIEW_ATTENDANCE)) return new RowRead(Status.DENIED, null);
                var rows = query(c, AttendanceJdbcSql.BY_ID, args(id), AttendanceJdbcRepository::mapRow);
                if (rows.isEmpty()) return new RowRead(Status.NOT_FOUND, null);
                if (rows.size() != 1 || rows.get(0).id() != id) throw rejected();
                if (rows.get(0).isDeleted() && !authorized(c, actor, false, Permission.RESTORE_ATTENDANCE)) return new RowRead(Status.DENIED, null);
                return new RowRead(Status.READY, rows.get(0));
            });
        } catch (SQLException | RuntimeException failure) { return new RowRead(Status.UNAVAILABLE, null); }
    }

    @Override public HistoryRead history(StaffPrincipal actor, long id, Instant requested) {
        if (!validActor(actor) || id <= 0 || !validTime(requested)) return new HistoryRead(Status.INPUT_INVALID, null, List.of());
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!authorized(c, actor, false, Permission.VIEW_ATTENDANCE_HISTORY)) return new HistoryRead(Status.DENIED, null, List.of());
                var rows = query(c, AttendanceJdbcSql.BY_ID, args(id), AttendanceJdbcRepository::mapRow);
                if (rows.isEmpty()) return new HistoryRead(Status.NOT_FOUND, null, List.of());
                if (rows.size() != 1 || rows.get(0).id() != id) throw rejected();
                if (rows.get(0).isDeleted() && !authorized(c, actor, false, Permission.RESTORE_ATTENDANCE)) return new HistoryRead(Status.DENIED, null, List.of());
                var history = query(c, AttendanceJdbcSql.HISTORY_BY_ATTENDANCE, args(id), rs -> new History(requiredLong(rs, "id"), requiredLong(rs, "attendance_id"),
                        rs.getString("operation_type"), rs.getString("before_data"), rs.getString("after_data"), requiredLong(rs, "staff_id"),
                        rs.getString("reason"), requiredLong(rs, "operated_at_epoch_ms")));
                return new HistoryRead(Status.READY, rows.get(0), history);
            });
        } catch (SQLException | RuntimeException failure) { return new HistoryRead(Status.UNAVAILABLE, null, List.of()); }
    }

    @Override public ListRead list(StaffPrincipal actor, ListCriteria criteria, Instant requested) {
        if (!validActor(actor) || criteria == null || !validTime(requested)) return ListRead.of(Status.INPUT_INVALID);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!authorized(c, actor, false, criteria.deleted() ? Permission.RESTORE_ATTENDANCE : Permission.VIEW_ATTENDANCE)) return ListRead.of(Status.DENIED);
                boolean byUser = criteria.userId() != null;
                Binder filter = ps -> { ps.setString(1, criteria.date().toString()); ps.setLong(2, criteria.deleted() ? 1 : 0); if (byUser) ps.setLong(3, criteria.userId()); };
                var counts = query(c, AttendanceJdbcSql.count(byUser), filter, rs -> rs.getLong(1));
                if (counts.size() != 1 || counts.get(0) < 0) throw rejected();
                long total = counts.get(0), max = total == 0 ? 1 : (total - 1) / PAGE_SIZE + 1, page = Math.min(criteria.page(), max);
                var entries = query(c, AttendanceJdbcSql.page(byUser), ps -> { filter.bind(ps); ps.setLong(byUser ? 4 : 3, (page - 1) * PAGE_SIZE); }, rs -> {
                    var row = mapRow(rs);
                    var user = new User(row.userId(), rs.getString("u_name"), rs.getString("u_name_kana"), LocalDate.parse(rs.getString("u_start")), date(rs.getString("u_end")),
                            UserStatus.valueOf(rs.getString("u_status")), requiredLong(rs, "u_version"), requiredLong(rs, "u_created"), requiredLong(rs, "u_updated"));
                    return new ListEntry(row, user);
                });
                if (entries.size() > PAGE_SIZE) throw rejected();
                return new ListRead(Status.READY, entries, total, page);
            });
        } catch (SQLException | RuntimeException failure) { return ListRead.of(Status.UNAVAILABLE); }
    }

    @Override public WriteResult change(StaffPrincipal actor, Command command, Instant requested, String sourceAddress, WriteGuard guard) {
        if (!validActor(actor) || !AttendanceChangePolicy.validCommand(command) || guard == null || !validTime(requested)) return WriteResult.of(Status.INPUT_INVALID);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> apply(c, actor, command, requested, sourceAddress, guard));
        } catch (SQLException | RuntimeException failure) { return WriteResult.of(classify(failure)); }
    }

    private WriteResult apply(Connection c, StaffPrincipal actor, Command cmd, Instant requested, String address, WriteGuard guard) {
        if (!authorized(c, actor, true, AttendanceChangePolicy.permission(cmd.operation()))) return WriteResult.of(Status.DENIED);
        Snapshot locked = snapshot(c, cmd.userId(), cmd.date(), true);
        if (locked == null) return WriteResult.of(Status.NOT_FOUND);
        Instant now = clock.instant();                       // sampled only after every lock is held
        if (!validTime(now) || now.isBefore(requested)) throw rejected();
        Gate gate = guard.recheck(locked, now);              // exactly once, before any business write or success audit
        if (gate == null) throw rejected();
        if (gate.status() != Status.READY) {
            if (AttendanceManagementResult.successful(gate.status()) || gate.status() == Status.ROLLED_BACK
                    || gate.status() == Status.COMMIT_UNKNOWN || gate.status() == Status.COMMITTED_UNSAFE) throw rejected();
            return WriteResult.of(gate.status());
        }
        Plan plan = gate.plan();
        if (!plan.planned() || !cmd.equals(plan.premises().command()) || now.toEpochMilli() != plan.operationMs() || plan.actorId() != actor.staffId()) throw rejected();
        if (plan.status() == Status.UNCHANGED) return new WriteResult(Status.UNCHANGED, plan.before()); // no row, history or audit write
        long ms = plan.operationMs(), staff = actor.staffId();
        Attendance saved;
        if (cmd.operation() == Operation.CREATE) {
            var v = plan.premises().values();
            update(c, AttendanceJdbcSql.INSERT, cmd.userId(), cmd.date().toString(), v.type().name(), clock(v.start()), clock(v.end()), v.source().name(),
                    num(v.actual().start().epochSecond()), num(v.actual().end().epochSecond()), text(v.contact()), method(v.actual().start().method()),
                    method(v.actual().end().method()), text(v.note()), staff, staff, ms, ms);
            var ids = query(c, AttendanceJdbcSql.LAST_ID, ps -> { }, rs -> rs.getLong(1));
            if (ids.size() != 1 || ids.get(0) <= 0) throw rejected();
            saved = reread(c, ids.get(0), plan.after(ids.get(0)));
        } else {
            long id = cmd.targetId();
            switch (cmd.operation()) {
                case CORRECT -> { var v = plan.premises().values();
                    update(c, AttendanceJdbcSql.CORRECT, v.type().name(), clock(v.start()), clock(v.end()), v.source().name(), num(v.actual().start().epochSecond()),
                            num(v.actual().end().epochSecond()), text(v.contact()), method(v.actual().start().method()), method(v.actual().end().method()), text(v.note()),
                            staff, plan.nextVersion(), ms, id, cmd.userId(), cmd.expectedVersion()); }
                case DELETE -> update(c, AttendanceJdbcSql.DELETE, ms, staff, staff, plan.nextVersion(), ms, id, cmd.userId(), cmd.expectedVersion());
                case RESTORE -> update(c, AttendanceJdbcSql.RESTORE, staff, plan.nextVersion(), ms, id, cmd.userId(), cmd.expectedVersion());
                default -> throw rejected();
            }
            saved = reread(c, id, plan.after(id));
        }
        var change = gate.history(saved);                    // complete history built from the row actually saved
        update(c, AttendanceJdbcSql.HISTORY_INSERT, saved.id(), change.operation().name(), change.beforeJson() == null ? "" : change.beforeJson(),
                change.afterJson(), staff, text(change.reason()), ms);
        String details = "warnings=" + (plan.warnings().isEmpty() ? "NONE" : plan.warnings().stream().map(Enum::name).sorted().collect(Collectors.joining(",")));
        String op = "ATTENDANCE_" + cmd.operation().name();
        if (StaffJdbcSql.validAddress(address)) update(c, AttendanceJdbcSql.AUDIT_SUCCESS_ADDRESS, ms, staff, op, Long.toString(saved.id()), address, details);
        else update(c, AttendanceJdbcSql.AUDIT_SUCCESS, ms, staff, op, Long.toString(saved.id()), details);
        return new WriteResult(plan.status(), saved);
    }
    /** The row read back under the lock must equal the planned row exactly; anything else rolls everything back. */
    private static Attendance reread(Connection c, long id, Attendance expected) {
        var rows = query(c, AttendanceJdbcSql.BY_ID_LOCK, args(id), AttendanceJdbcRepository::mapRow);
        if (rows.size() != 1 || !rows.get(0).equals(expected)) throw rejected();
        return rows.get(0);
    }
    private static String clock(LocalTime t) { return t == null ? "" : String.format("%02d:%02d:%02d", t.getHour(), t.getMinute(), t.getSecond()); }
    private static Long num(Long v) { return v == null ? -1L : v; }
    private static String method(RegistrationMethod m) { return m == null ? "" : m.name(); }
    private static String text(String s) { return s == null ? "" : s; }

    static Status classify(Throwable failure) {
        return switch (StaffJdbcRepository.classify(failure)) {
            case NOT_STARTED -> Status.UNAVAILABLE; case ROLLED_BACK -> Status.ROLLED_BACK;
            case COMMITTED_UNSAFE -> Status.COMMITTED_UNSAFE; default -> Status.COMMIT_UNKNOWN;
        };
    }
}
