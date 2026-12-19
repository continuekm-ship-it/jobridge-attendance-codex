package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.dto.UserManagementResult.*;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Operation;
import jp.jobridge.attendance.service.UserChangePolicy;

/** QR-IMPL10 (slice 2a): JDBC implementation candidate of {@link UserRepository}. Unwired: no Spring registration, no SQL allow-list entry.
 * Lock order of every writer: staff -> user -> QR credential -> status history. Reads use one RR snapshot per call. */
final class UserJdbcRepository implements UserRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final UserChangePolicy policy = new UserChangePolicy();
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    UserJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private static IllegalStateException rejected() { return new IllegalStateException("USER_JDBC_OPERATION_REJECTED"); }

    private static <T> List<T> query(Connection c, String sql, Binder bind, Mapper<T> mapper) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                var rows = new ArrayList<T>();
                while (rs.next()) rows.add(mapper.map(rs));
                return rows;
            }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static void update(Connection c, String sql, Object... values) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] instanceof Long l) ps.setLong(i + 1, l);
                else if (values[i] instanceof String s) ps.setString(i + 1, s);
                else throw rejected();
            }
            if (ps.executeUpdate() != 1) throw rejected();
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static Binder ids(Object... values) {
        return ps -> {
            for (int i = 0; i < values.length; i++) {
                if (values[i] instanceof Long l) ps.setLong(i + 1, l); else ps.setString(i + 1, (String) values[i]);
            }
        };
    }
    private static long requiredLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v; }
    private static LocalDate date(String v) { return v == null ? null : LocalDate.parse(v); }

    private static User mapUser(ResultSet rs) throws SQLException {
        return new User(requiredLong(rs, "id"), rs.getString("name"), rs.getString("name_kana"),
                LocalDate.parse(rs.getString("enrollment_start_date")), date(rs.getString("enrollment_end_date")),
                UserStatus.valueOf(rs.getString("status")), requiredLong(rs, "version"),
                requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
    }
    private static UserStatusHistory mapHistory(ResultSet rs) throws SQLException {
        return new UserStatusHistory(requiredLong(rs, "id"), requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("effective_from_date")),
                UserStatus.valueOf(rs.getString("status")), LocalDate.parse(rs.getString("enrollment_start_date")),
                date(rs.getString("enrollment_end_date")), requiredLong(rs, "recorded_by_staff_id"), requiredLong(rs, "recorded_at_epoch_ms"));
    }
    private static long count(Connection c, String sql, Binder bind) {
        var rows = query(c, sql, bind, rs -> rs.getLong(1));
        if (rows.size() != 1 || rows.get(0) < 0) throw rejected();
        return rows.get(0);
    }
    private static boolean validTime(Instant t) {
        try { return t != null && t.toEpochMilli() >= 0; } catch (ArithmeticException invalid) { return false; }
    }
    private static boolean validActor(StaffPrincipal a) { return a != null && a.staffId() > 0 && a.authVersion() > 0; }

    /** Re-authorizes against the stored row (never the in-memory principal alone). */
    private boolean authorized(Connection c, StaffPrincipal actor, boolean lock) {
        var rows = query(c, lock ? UserJdbcSql.STAFF_LOCK : UserJdbcSql.STAFF_READ, ids(actor.staffId()), rs -> {
            boolean ok = requiredLong(rs, "id") == actor.staffId() && rs.getInt("is_active") == 1
                    && requiredLong(rs, "auth_version") == actor.authVersion()
                    && rs.getInt("must_change_password") == 0;
            StaffRole role = StaffRole.valueOf(rs.getString("role"));
            return ok && role == actor.role() && authorization.isAllowed(ActorType.STAFF, role, false, Permission.MANAGE_USERS);
        });
        return rows.size() == 1 && rows.get(0);
    }

    private <T> T read(Function<Connection, T> work, Function<Status, T> failure) {
        try { return source.inTransaction(TX_TIMEOUT_SECONDS, work); }
        catch (SQLException | RuntimeException error) { return failure.apply(Status.UNAVAILABLE); }
    }

    @Override public Listing search(StaffPrincipal actor, SearchCriteria criteria, Instant requested) {
        if (!validActor(actor) || criteria == null || !validTime(requested)) return Listing.failure(Status.DENIED);
        return read(c -> {
            if (!authorized(c, actor, false)) return Listing.failure(Status.DENIED);
            boolean like = criteria.likePattern() != null, status = criteria.status() != null;
            Binder filter = ps -> {
                int n = 1;
                if (like) { ps.setString(n++, criteria.likePattern()); ps.setString(n++, criteria.likePattern()); }
                if (status) ps.setString(n, criteria.status().name());
            };
            long total = count(c, UserJdbcSql.count(like, status), filter);
            long max = total == 0 ? 1 : (total - 1) / PAGE_SIZE + 1;
            long page = Math.min(criteria.requestedPage(), max);
            int params = (like ? 2 : 0) + (status ? 1 : 0);
            var users = query(c, UserJdbcSql.page(like, status), ps -> { filter.bind(ps); ps.setLong(params + 1, (page - 1) * PAGE_SIZE); },
                    UserJdbcRepository::mapUser);
            if (users.size() > PAGE_SIZE) throw rejected();
            return new Listing(Status.SUCCESS, users, total, page);
        }, Listing::failure);
    }

    @Override public Detail detail(StaffPrincipal actor, long userId, Instant requested) {
        if (!validActor(actor) || userId <= 0 || !validTime(requested)) return Detail.failure(Status.DENIED);
        return read(c -> {
            if (!authorized(c, actor, false)) return Detail.failure(Status.DENIED);
            var users = query(c, UserJdbcSql.USER_READ, ids(userId), UserJdbcRepository::mapUser);
            if (users.isEmpty()) return Detail.failure(Status.NOT_FOUND);
            if (users.size() != 1 || users.get(0).id() != userId) throw rejected();
            return new Detail(Status.SUCCESS, users.get(0), query(c, UserJdbcSql.HISTORY_ALL, ids(userId), UserJdbcRepository::mapHistory));
        }, Detail::failure);
    }

    private record QrRow(long id, long issuedAt) {}
    private static List<QrRow> activeQr(Connection c, long userId, boolean lock) {
        return query(c, lock ? UserJdbcSql.QR_ACTIVE_LOCK : UserJdbcSql.QR_ACTIVE, ids(userId),
                rs -> new QrRow(requiredLong(rs, "id"), requiredLong(rs, "issued_at_epoch_ms")));
    }
    private static boolean sameName(Connection c, String name, Long otherThan) {
        return otherThan == null ? count(c, UserJdbcSql.SAME_NAME, ids(name)) > 0
                : count(c, UserJdbcSql.SAME_NAME_OTHER, ids(name, otherThan)) > 0;
    }

    @Override public Preview preview(StaffPrincipal actor, Binding command, Instant requested) {
        if (!validActor(actor) || command == null || !validTime(requested)) return Preview.failure(Status.DENIED);
        return read(c -> {
            if (!authorized(c, actor, false)) return Preview.failure(Status.DENIED);
            if (command.operation() == Operation.CREATE)
                return new Preview(Status.READY, null, null, 0, null, sameName(c, command.input().name(), null));
            var users = query(c, UserJdbcSql.USER_READ, ids(command.targetId()), UserJdbcRepository::mapUser);
            if (users.isEmpty()) return Preview.failure(Status.NOT_FOUND);
            if (users.size() != 1 || users.get(0).id() != command.targetId()) throw rejected();
            var history = query(c, UserJdbcSql.HISTORY_LATEST, ids(command.targetId()), UserJdbcRepository::mapHistory);
            var qr = activeQr(c, command.targetId(), false);
            return new Preview(Status.READY, users.get(0), history.isEmpty() ? null : history.get(0), qr.size(),
                    qr.size() == 1 ? qr.get(0).issuedAt() : null, sameName(c, command.input().name(), command.targetId()));
        }, Preview::failure);
    }

    @Override public WriteResult change(StaffPrincipal actor, Binding confirmed, Instant requested, String sourceAddress) {
        if (!validActor(actor) || confirmed == null || !validTime(requested)) return new WriteResult(Status.NOT_STARTED, null);
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> apply(c, actor, confirmed, requested, sourceAddress));
        } catch (SQLException | RuntimeException failure) { return new WriteResult(classify(failure), null); }
    }

    private WriteResult apply(Connection c, StaffPrincipal actor, Binding cmd, Instant requested, String address) {
        if (!authorized(c, actor, true)) return new WriteResult(Status.DENIED, null);
        boolean create = cmd.operation() == Operation.CREATE;
        User current = null; UserStatusHistory latest = null; List<QrRow> qr = List.of();
        if (!create) {
            var users = query(c, UserJdbcSql.USER_LOCK, ids(cmd.targetId()), UserJdbcRepository::mapUser);
            if (users.isEmpty()) return new WriteResult(Status.NOT_FOUND, null);
            if (users.size() != 1 || users.get(0).id() != cmd.targetId()) throw rejected();
            current = users.get(0);
            qr = activeQr(c, current.id(), true);
            var h = query(c, UserJdbcSql.HISTORY_LATEST_LOCK, ids(current.id()), UserJdbcRepository::mapHistory);
            latest = h.isEmpty() ? null : h.get(0);
            if (qr.size() > 1) return new WriteResult(Status.INCONSISTENT_STATE, null);
        }
        boolean same = sameName(c, cmd.input().name(), create ? null : cmd.targetId());
        Instant now = clock.instant();                       // sampled only after every lock is held
        if (!validTime(now) || now.isBefore(requested)) throw rejected();
        var input = cmd.input();
        UserChangePolicy.Plan plan = create ? policy.planCreate(actor, input, now, same)
                : policy.planUpdate(actor, current, latest, qr.isEmpty() ? null : qr.get(0).issuedAt(), cmd.expectedVersion(),
                        input, cmd.requestedEffectiveDate(), now, same);
        switch (plan.result()) {
            case CREATE_PLAN, UPDATE_PLAN, UNCHANGED_PLAN -> { }
            case DENIED -> { return new WriteResult(Status.DENIED, null); }
            case INVALID_INPUT -> { return new WriteResult(Status.INVALID_INPUT, null); }
            case NOT_FOUND -> { return new WriteResult(Status.NOT_FOUND, null); }
            case VERSION_CONFLICT -> { return new WriteResult(Status.CONFLICT, null); }
            case INCONSISTENT_STATE -> { return new WriteResult(Status.INCONSISTENT_STATE, null); }
            case CLOCK_REGRESSION -> { return new WriteResult(Status.CLOCK_REGRESSION, null); }
            case VERSION_OVERFLOW -> { return new WriteResult(Status.VERSION_OVERFLOW, null); }
        }
        if (!plan.confirmations().equals(cmd.reasons())) return new WriteResult(Status.RECONFIRM_REQUIRED, null);
        long ms = now.toEpochMilli(), staff = actor.staffId();
        var n = plan.normalized();
        if (plan.result() == UserChangePolicy.Result.CREATE_PLAN) {
            var values = new ArrayList<Object>();
            values.add(n.name()); if (n.kana() != null) values.add(n.kana());
            values.add(n.start().toString()); if (n.end() != null) values.add(n.end().toString());
            values.add(n.status().name()); values.add(ms); values.add(ms);
            update(c, UserJdbcSql.insert(n.kana() != null, n.end() != null), values.toArray());
            long id = count(c, UserJdbcSql.LAST_ID, ps -> { });
            if (id <= 0) throw rejected();
            var created = query(c, UserJdbcSql.USER_LOCK, ids(id), UserJdbcRepository::mapUser);
            if (created.size() != 1 || !sameValues(created.get(0), n, 1, ms, ms)) throw rejected();
            insertHistory(c, id, plan, n, staff, ms);
            audit(c, "USER_CREATE", staff, id, ms, address);
            return new WriteResult(Status.CREATED, id);
        }
        long id = current.id();
        if (plan.result() == UserChangePolicy.Result.UNCHANGED_PLAN) {
            audit(c, "USER_UNCHANGED", staff, id, ms, address);
            return new WriteResult(Status.UNCHANGED, id);
        }
        var values = new ArrayList<Object>();
        values.add(n.name()); if (n.kana() != null) values.add(n.kana());
        values.add(n.start().toString()); if (n.end() != null) values.add(n.end().toString());
        values.add(n.status().name()); values.add(plan.nextVersion()); values.add(ms); values.add(id); values.add(current.version());
        update(c, UserJdbcSql.update(n.kana() != null, n.end() != null), values.toArray());
        if (plan.historyDate() != null) insertHistory(c, id, plan, n, staff, ms);
        if (plan.revokeQr()) {
            update(c, UserJdbcSql.QR_REVOKE, ms, staff, qr.get(0).id(), id);
            audit(c, "USER_QR_REVOKE_ON_STATUS", staff, id, ms, address);
        }
        audit(c, "USER_UPDATE", staff, id, ms, address);
        return new WriteResult(Status.UPDATED, id);
    }
    private static boolean sameValues(User u, UserChangePolicy.Input n, long version, long created, long updated) {
        return u.name().equals(n.name()) && Objects.equals(u.nameKana(), n.kana()) && u.enrollmentStartDate().equals(n.start())
                && Objects.equals(u.enrollmentEndDate(), n.end()) && u.status() == n.status() && u.version() == version
                && u.createdAtEpochMs() == created && u.updatedAtEpochMs() == updated;
    }
    private static void insertHistory(Connection c, long id, UserChangePolicy.Plan plan, UserChangePolicy.Input n, long staff, long ms) {
        var values = new ArrayList<Object>();
        values.add(id); values.add(plan.historyDate().toString()); values.add(n.status().name()); values.add(n.start().toString());
        if (n.end() != null) values.add(n.end().toString());
        values.add(staff); values.add(ms);
        update(c, UserJdbcSql.history(n.end() != null), values.toArray());
    }
    private static void audit(Connection c, String operation, long staff, long id, long ms, String address) {
        if (StaffJdbcSql.validAddress(address)) update(c, UserJdbcSql.AUDIT_SUCCESS_ADDRESS, ms, staff, operation, Long.toString(id), address);
        else update(c, UserJdbcSql.AUDIT_SUCCESS, ms, staff, operation, Long.toString(id));
    }

    static Status classify(Throwable failure) {
        var outcome = StaffJdbcRepository.classify(failure);
        return switch (outcome) {
            case NOT_STARTED -> Status.NOT_STARTED; case ROLLED_BACK -> Status.ROLLED_BACK;
            case COMMITTED_UNSAFE -> Status.COMMITTED_UNSAFE; default -> Status.COMMIT_UNKNOWN;
        };
    }
}
