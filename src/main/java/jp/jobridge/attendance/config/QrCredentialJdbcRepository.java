package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.service.QrCredentialService.Decision;
import jp.jobridge.attendance.service.QrCredentialService.Plan;
import jp.jobridge.attendance.service.QrPunchPolicy;

/** QR-IMPL20 (slice 6c-2): JDBC implementation candidate for issuing / reissuing / revoking a user's QR credential. Unwired.
 * Executes only a READY {@link Plan} made by QrCredentialService (only the token hash is ever seen here).
 * Lock order: staff -> user -> the user's active credential. Under the locks it re-authorizes the administrator (MANAGE_USER_QR, stored auth version),
 * requires the user version to equal the plan's, the locked active credential to equal the plan's previous one (or none for ISSUE), re-checks eligibility for
 * ISSUE/REISSUE, and requires the clock sampled after the locks to be at or after, and within one minute of, the plan time. Anything else writes nothing (NOT_STARTED).
 * The one-active-credential rule is also enforced by the table's unique key. Uncertain commits are UNKNOWN and must not be retried. */
final class QrCredentialJdbcRepository implements QrCredentialRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private static final long MAX_PLAN_AGE_MS = 60_000;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();
    private final QrPunchPolicy policy = new QrPunchPolicy();

    QrCredentialJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private static IllegalStateException rejected() { return new IllegalStateException("QR_CREDENTIAL_JDBC_OPERATION_REJECTED"); }
    private static WriteResult none() { return new WriteResult(Outcome.NOT_STARTED, null); }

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
    private static long requiredLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v; }
    private static LocalDate date(String v) { return v == null ? null : LocalDate.parse(v); }
    private static User mapUser(ResultSet rs) throws SQLException {
        return new User(requiredLong(rs, "id"), rs.getString("name"), rs.getString("name_kana"),
                LocalDate.parse(rs.getString("enrollment_start_date")), date(rs.getString("enrollment_end_date")),
                UserStatus.valueOf(rs.getString("status")), requiredLong(rs, "version"),
                requiredLong(rs, "created_at_epoch_ms"), requiredLong(rs, "updated_at_epoch_ms"));
    }
    private static Active mapActive(ResultSet rs) throws SQLException {
        return new Active(requiredLong(rs, "id"), requiredLong(rs, "user_id"), rs.getString("token_hash"), requiredLong(rs, "issued_at_epoch_ms"));
    }
    private boolean authorized(Connection c, long staffId, long authVersion) {
        var rows = query(c, QrCredentialJdbcSql.STAFF_LOCK, ps -> ps.setLong(1, staffId), rs -> {
            boolean ok = requiredLong(rs, "id") == staffId && rs.getInt("is_active") == 1
                    && requiredLong(rs, "auth_version") == authVersion && rs.getInt("must_change_password") == 0;
            StaffRole role = StaffRole.valueOf(rs.getString("role"));
            return ok && authorization.isAllowed(ActorType.STAFF, role, false, Permission.MANAGE_USER_QR);
        });
        return rows.size() == 1 && rows.get(0);
    }
    private static void audit(Connection c, String operation, long staff, long credentialId, long ms) {
        update(c, QrCredentialJdbcSql.AUDIT, ms, staff, operation, Long.toString(credentialId));
    }
    private static long lastId(Connection c) {
        var id = query(c, QrCredentialJdbcSql.LAST_ID, ps -> { }, rs -> rs.getLong(1));
        if (id.size() != 1 || id.get(0) <= 0) throw rejected();
        return id.get(0);
    }

    /** Persists a READY plan; authVersion is the administrator's version the caller authenticated with. */
    WriteResult write(Plan plan, long authVersion) {
        if (plan == null || plan.decision() != Decision.READY || authVersion <= 0) return none();
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> apply(c, plan, authVersion));
        } catch (SQLException | RuntimeException failure) { return new WriteResult(classify(failure), null); }
    }

    private WriteResult apply(Connection c, Plan plan, long authVersion) {
        long staff = plan.staffId(), userId = plan.userId();
        if (!authorized(c, staff, authVersion)) return none();
        var users = query(c, QrCredentialJdbcSql.USER_LOCK, ps -> ps.setLong(1, userId), QrCredentialJdbcRepository::mapUser);
        if (users.isEmpty()) return none();
        if (users.size() != 1 || users.get(0).id() != userId) throw rejected();
        User user = users.get(0);
        if (user.version() != plan.userVersion()) return none();
        var actives = query(c, QrCredentialJdbcSql.ACTIVE_LOCK, ps -> ps.setLong(1, userId), QrCredentialJdbcRepository::mapActive);
        if (actives.size() > 1) throw rejected();
        Active active = actives.isEmpty() ? null : actives.get(0);
        if (!Objects.equals(active, plan.previous())) return none();        // stale: another change got in first
        long now = clock.instant().toEpochMilli();                            // sampled only after every lock is held
        if (now < plan.operationEpochMs() || now - plan.operationEpochMs() > MAX_PLAN_AGE_MS) return none();
        long at = plan.operationEpochMs();
        if (plan.operation() != Operation.REVOKE) {
            if (user.updatedAtEpochMs() > at || !policy.eligibleForIssue(user, policy.targetDate(at))) return none();
        }
        if (active != null) update(c, QrCredentialJdbcSql.REVOKE, at, staff, active.id(), userId, active.tokenHash());
        if (plan.operation() == Operation.REVOKE) {
            audit(c, "QR_REVOKE", staff, active.id(), at);
            return new WriteResult(Outcome.COMMITTED, active.id());
        }
        update(c, QrCredentialJdbcSql.INSERT, userId, plan.newHash(), at, staff);
        long id = lastId(c);
        audit(c, plan.operation() == Operation.ISSUE ? "QR_ISSUE" : "QR_REISSUE", staff, id, at);
        return new WriteResult(Outcome.COMMITTED, id);
    }

    static Outcome classify(Throwable failure) {
        return switch (StaffJdbcRepository.classify(failure)) {
            case NOT_STARTED -> Outcome.NOT_STARTED;
            case ROLLED_BACK -> Outcome.ROLLED_BACK;
            default -> Outcome.UNKNOWN;
        };
    }
}
