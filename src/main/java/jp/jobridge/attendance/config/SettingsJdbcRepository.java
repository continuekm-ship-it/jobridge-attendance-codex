package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Objects;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;

/** QR-IMPL14 (slice 6a): JDBC candidate of {@link SettingsRepository}. Unwired. Lock order: staff -> settings row. An absent row is never created here
 * (it is seeded separately). The settings UPDATE and the success audit row commit together or not at all. */
final class SettingsJdbcRepository implements SettingsRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    SettingsJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }
    private static IllegalStateException rejected() { return new IllegalStateException("SETTINGS_JDBC_OPERATION_REJECTED"); }
    private static void bind(PreparedStatement ps, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) { if (values[i] instanceof Long l) ps.setLong(i + 1, l); else ps.setString(i + 1, (String) values[i]); }
    }
    private static void update(Connection c, String sql, Object... values) {
        try (PreparedStatement ps = c.prepareStatement(sql)) { bind(ps, values); if (ps.executeUpdate() != 1) throw rejected(); }
        catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private boolean authorized(Connection c, StaffPrincipal actor) {
        try (PreparedStatement ps = c.prepareStatement(OperationsJdbcSql.STAFF_LOCK)) {
            bind(ps, actor.staffId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return false;
                long id = rs.getLong("id"); int active = rs.getInt("is_active"); long av = rs.getLong("auth_version"); int must = rs.getInt("must_change_password");
                StaffRole role = StaffRole.valueOf(rs.getString("role"));
                if (rs.next()) throw rejected();
                return id == actor.staffId() && active == 1 && av == actor.authVersion() && must == 0 && role == actor.role()
                        && authorization.isAllowed(ActorType.STAFF, role, false, Permission.MANAGE_SETTINGS);
            }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }

    @Override public Outcome change(Update u) {
        if (u == null || u.key() != jp.jobridge.attendance.service.operations.SettingsPolicy.Key.NOTIFICATION_SOUND || u.actor() == null
                || u.actor().staffId() <= 0 || u.actor().authVersion() <= 0 || u.expectedVersion() <= 0 || u.expectedVersion() >= Long.MAX_VALUE
                || u.requestedAt() == null) return Outcome.NOT_STARTED;
        try { if (u.requestedAt().toEpochMilli() < 0) return Outcome.NOT_STARTED; } catch (ArithmeticException invalid) { return Outcome.NOT_STARTED; }
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> apply(c, u));
        } catch (SQLException | RuntimeException failure) { return classify(failure); }
    }

    private Outcome apply(Connection c, Update u) {
        if (!authorized(c, u.actor())) return Outcome.DENIED;
        String before; long version;
        try (PreparedStatement ps = c.prepareStatement(OperationsJdbcSql.SETTING_LOCK)) {
            bind(ps, OperationsJdbcSql.KEY);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw rejected();             // an absent row is never initialized here
                before = rs.getString("value"); version = rs.getLong("version");
                if (rs.wasNull() || rs.next()) throw rejected();
            }
        } catch (SQLException failure) { throw rejected(); }
        if (!"true".equals(before) && !"false".equals(before)) throw rejected();
        if (version != u.expectedVersion()) return Outcome.CONFLICT;
        Instant now = clock.instant();                          // sampled after the locks
        long ms = now.toEpochMilli();
        if (ms < 0 || now.isBefore(u.requestedAt())) throw rejected();
        String after = Boolean.toString(u.enabled());
        update(c, OperationsJdbcSql.SETTING_UPDATE, after, u.actor().staffId(), version + 1, ms, OperationsJdbcSql.KEY, version);
        update(c, OperationsJdbcSql.AUDIT_SETTINGS, ms, u.actor().staffId(), "key=" + OperationsJdbcSql.KEY + ",before=" + before + ",after=" + after + ",version=" + (version + 1));
        return Outcome.COMMITTED;
    }

    static Outcome classify(Throwable failure) {
        return switch (StaffJdbcRepository.classify(failure)) {
            case NOT_STARTED -> Outcome.NOT_STARTED; case ROLLED_BACK -> Outcome.ROLLED_BACK;
            default -> Outcome.UNKNOWN;                         // COMMITTED_UNSAFE / COMMIT_UNKNOWN: never replayed, never reported as success
        };
    }
}
