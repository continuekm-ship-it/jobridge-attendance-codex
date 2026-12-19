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
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Status;
import jp.jobridge.attendance.model.BaseSchedule;
import jp.jobridge.attendance.model.DailySchedule;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.repository.ScheduleRepository;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;

/** QR-IMPL11 (slice 2b): JDBC implementation candidate of {@link ScheduleRepository}. Unwired. Never writes attendance, history or users.
 * Lock order of the writer: staff -> user -> latest history -> base schedules -> daily schedules -> attendance (shared). */
final class ScheduleJdbcRepository implements ScheduleRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    ScheduleJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private static IllegalStateException rejected() { return new IllegalStateException("SCHEDULE_JDBC_OPERATION_REJECTED"); }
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
    private static Binder id(long v) { return ps -> ps.setLong(1, v); }
    private static long requiredLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v; }
    private static LocalTime time(ResultSet rs, String column) throws SQLException { String v = rs.getString(column); return v == null ? null : LocalTime.parse(v); }
    private static boolean validTime(Instant t) { try { return t != null && t.toEpochMilli() >= 0; } catch (ArithmeticException invalid) { return false; } }
    private static boolean validActor(StaffPrincipal a) { return a != null && a.staffId() > 0 && a.authVersion() > 0; }

    private boolean authorized(Connection c, StaffPrincipal actor, boolean lock) {
        var rows = query(c, lock ? ScheduleJdbcSql.STAFF_LOCK : ScheduleJdbcSql.STAFF_READ, id(actor.staffId()), rs -> {
            boolean ok = requiredLong(rs, "id") == actor.staffId() && rs.getInt("is_active") == 1
                    && requiredLong(rs, "auth_version") == actor.authVersion() && rs.getInt("must_change_password") == 0;
            StaffRole role = StaffRole.valueOf(rs.getString("role"));
            return ok && role == actor.role() && authorization.isAllowed(ActorType.STAFF, role, false, Permission.MANAGE_SCHEDULES);
        });
        return rows.size() == 1 && rows.get(0);
    }

    private static User mapUser(ResultSet rs) throws SQLException {
        String end = rs.getString("enrollment_end_date");
        return new User(requiredLong(rs, "id"), rs.getString("name"), rs.getString("name_kana"), LocalDate.parse(rs.getString("enrollment_start_date")),
                end == null ? null : LocalDate.parse(end), UserStatus.valueOf(rs.getString("status")), requiredLong(rs, "version"),
                requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
    }
    private static UserStatusHistory mapHistory(ResultSet rs) throws SQLException {
        String end = rs.getString("enrollment_end_date");
        return new UserStatusHistory(requiredLong(rs, "id"), requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("effective_from_date")),
                UserStatus.valueOf(rs.getString("status")), LocalDate.parse(rs.getString("enrollment_start_date")),
                end == null ? null : LocalDate.parse(end), requiredLong(rs, "recorded_by_staff_id"), requiredLong(rs, "recorded_at_epoch_ms"));
    }

    /** Null = user does not exist. Every list is complete (never "empty because a read failed": failures throw). */
    private Snapshot snapshot(Connection c, long userId, boolean lock) {
        var users = query(c, lock ? ScheduleJdbcSql.USER_LOCK : ScheduleJdbcSql.USER_READ, id(userId), ScheduleJdbcRepository::mapUser);
        if (users.isEmpty()) return null;
        if (users.size() != 1 || users.get(0).id() != userId) throw rejected();
        var h = query(c, lock ? ScheduleJdbcSql.HISTORY_LATEST_LOCK : ScheduleJdbcSql.HISTORY_LATEST, id(userId), ScheduleJdbcRepository::mapHistory);
        var bases = query(c, lock ? ScheduleJdbcSql.BASES_LOCK : ScheduleJdbcSql.BASES, id(userId), rs -> new BaseSchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("effective_from_date")), time(rs, "start_time"), time(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")));
        var dailies = query(c, lock ? ScheduleJdbcSql.DAILIES_LOCK : ScheduleJdbcSql.DAILIES, id(userId), rs -> new DailySchedule(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("schedule_date")), time(rs, "start_time"), time(rs, "end_time"), requiredLong(rs, "updated_by_staff_id"),
                requiredLong(rs, "version"), requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms")));
        var attendance = query(c, lock ? ScheduleJdbcSql.ATTENDANCE_LOCK : ScheduleJdbcSql.ATTENDANCE, id(userId), rs -> new AttendanceRef(requiredLong(rs, "id"), requiredLong(rs, "user_id"),
                LocalDate.parse(rs.getString("attendance_date")), requiredLong(rs, "version"), rs.getInt("is_deleted") == 1, requiredLong(rs, "updated_at_epoch_ms")));
        return new Snapshot(users.get(0), h.isEmpty() ? null : h.get(0), bases, dailies, attendance);
    }

    @Override public Read read(StaffPrincipal actor, long userId, Instant requested) {
        if (!validActor(actor) || userId <= 0 || !validTime(requested)) return new Read(Status.DENIED, null);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!authorized(c, actor, false)) return new Read(Status.DENIED, null);
                Snapshot s = snapshot(c, userId, false);
                if (s == null) return new Read(Status.NOT_FOUND, null);
                if (s.latest() == null) return new Read(Status.INTERNAL_ERROR, null); // a user without any history is not an empty schedule
                return new Read(Status.READY, s);
            });
        } catch (SQLException | RuntimeException failure) { return new Read(Status.UNAVAILABLE, null); }
    }

    private static final Set<Status> PASS_THROUGH = Set.of(Status.DENIED, Status.NOT_FOUND, Status.CONFLICT, Status.RECONFIRM_REQUIRED, Status.PAST_DATE,
            Status.READ_ONLY, Status.OUTSIDE_ENROLLMENT, Status.INCONSISTENT_STATE, Status.CLOCK_REGRESSION, Status.VERSION_OVERFLOW,
            Status.TOKEN_REJECTED, Status.COPY_UNAVAILABLE, Status.INVALID_INPUT);

    @Override public WriteResult change(StaffPrincipal actor, Command command, Instant requested, String sourceAddress, WriteGuard guard) {
        if (!validActor(actor) || command == null || guard == null || !validTime(requested)) return WriteResult.of(Status.NOT_STARTED);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> apply(c, actor, command, requested, sourceAddress, guard));
        } catch (SQLException | RuntimeException failure) { return WriteResult.of(classify(failure)); }
    }

    private WriteResult apply(Connection c, StaffPrincipal actor, Command cmd, Instant requested, String address, WriteGuard guard) {
        if (!authorized(c, actor, true)) return WriteResult.of(Status.DENIED);
        Snapshot locked = snapshot(c, cmd.userId(), true);
        if (locked == null) return WriteResult.of(Status.NOT_FOUND);
        Instant now = clock.instant();                       // sampled only after every lock is held
        if (!validTime(now) || now.isBefore(requested)) throw rejected();
        Gate gate = guard.recheck(locked, now);              // exactly once, before any business write or success audit
        if (gate == null) throw rejected();
        if (gate.status() != Status.READY) {
            if (!PASS_THROUGH.contains(gate.status())) throw rejected();
            return WriteResult.of(gate.status());
        }
        Plan plan = gate.plan();
        if (plan == null || !plan.planned() || !cmd.equals(plan.premises().command()) || !now.equals(plan.operationTime())) throw rejected();
        boolean base = cmd.kind() == Kind.BASE;
        long ms = now.toEpochMilli(), staff = actor.staffId();
        Times times = cmd.times();
        String details = "kind=" + cmd.kind() + " date=" + cmd.date() + " before=" + fmt(plan.before()) + " after=" + fmt(times);
        switch (plan.result()) {
            case CREATE_PLAN -> {
                var v = new ArrayList<Object>();
                v.add(cmd.userId()); v.add(cmd.date().toString());
                if (times.start() != null) v.add(clock(times.start()));
                if (times.end() != null) v.add(clock(times.end()));
                v.add(staff); v.add(ms); v.add(ms);
                update(c, ScheduleJdbcSql.insert(base, times.start() != null, times.end() != null), v.toArray());
                var ids = query(c, ScheduleJdbcSql.LAST_ID, ps -> { }, rs -> rs.getLong(1));
                if (ids.size() != 1 || ids.get(0) <= 0) throw rejected();
                long newId = ids.get(0);
                var again = snapshot(c, cmd.userId(), true);
                boolean present = base ? again.bases().stream().anyMatch(b -> b.id() == newId && b.version() == 1 && b.effectiveFromDate().equals(cmd.date())
                                && Objects.equals(b.startTime(), times.start()) && Objects.equals(b.endTime(), times.end()))
                        : again.dailies().stream().anyMatch(d -> d.id() == newId && d.version() == 1 && d.scheduleDate().equals(cmd.date())
                                && Objects.equals(d.startTime(), times.start()) && Objects.equals(d.endTime(), times.end()));
                if (!present) throw rejected();
                audit(c, "SCHEDULE_CREATE", staff, newId, ms, address, details);
                return new WriteResult(Status.CREATED, newId, 1L);
            }
            case UPDATE_PLAN -> {
                var v = new ArrayList<Object>();
                if (times.start() != null) v.add(clock(times.start()));
                if (times.end() != null) v.add(clock(times.end()));
                v.add(staff); v.add(plan.nextVersion()); v.add(ms); v.add(cmd.targetId()); v.add(cmd.userId()); v.add(cmd.expectedVersion());
                update(c, ScheduleJdbcSql.update(base, times.start() != null, times.end() != null), v.toArray());
                audit(c, "SCHEDULE_UPDATE", staff, cmd.targetId(), ms, address, details);
                return new WriteResult(Status.UPDATED, cmd.targetId(), plan.nextVersion());
            }
            case UNCHANGED_PLAN -> {
                audit(c, "SCHEDULE_UNCHANGED", staff, cmd.targetId(), ms, address, details);
                return new WriteResult(Status.UNCHANGED, cmd.targetId(), plan.nextVersion());
            }
            default -> throw rejected();
        }
    }
    private static String clock(LocalTime t) { return String.format("%02d:%02d:00", t.getHour(), t.getMinute()); }
    private static String fmt(Times t) { return (t == null || t.start() == null ? "-" : t.start().toString()) + "/" + (t == null || t.end() == null ? "-" : t.end().toString()); }
    private static void audit(Connection c, String operation, long staff, long target, long ms, String address, String details) {
        if (StaffJdbcSql.validAddress(address)) update(c, ScheduleJdbcSql.AUDIT_SUCCESS_ADDRESS, ms, staff, operation, Long.toString(target), address, details);
        else update(c, ScheduleJdbcSql.AUDIT_SUCCESS, ms, staff, operation, Long.toString(target), details);
    }
    static Status classify(Throwable failure) {
        return switch (StaffJdbcRepository.classify(failure)) {
            case NOT_STARTED -> Status.NOT_STARTED; case ROLLED_BACK -> Status.ROLLED_BACK;
            case COMMITTED_UNSAFE -> Status.COMMITTED_UNSAFE; default -> Status.COMMIT_UNKNOWN;
        };
    }
}
