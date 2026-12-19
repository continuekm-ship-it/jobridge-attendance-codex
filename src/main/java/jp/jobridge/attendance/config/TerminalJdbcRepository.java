package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.repository.TerminalRepository;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.service.TerminalRegistrationService.Decision;
import jp.jobridge.attendance.service.TerminalRegistrationService.Plan;

/** QR-IMPL20 (slice 6c-1): JDBC implementation candidate for terminal registration / reissue / revocation. Unwired: no Spring registration, no SQL allow-list entry.
 * Executes only a READY {@link Plan} made by TerminalRegistrationService (the raw token is never seen here; only its hash).
 * Under the locks (staff -> terminal) it re-authorizes the administrator against the stored row, requires the locked terminal row to equal the plan's previous row,
 * and requires the clock sampled after the locks to be at or after, and within one minute of, the plan time. Anything else writes nothing (NOT_STARTED).
 * A new terminal always gets the initial BLOCKED/INITIAL guard row in the same transaction; the guard is never touched for reissue or revoke.
 * Uncertain commits are reported as UNKNOWN and must not be retried. */
final class TerminalJdbcRepository implements TerminalRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private static final long MAX_PLAN_AGE_MS = 60_000;
    private final ValidatingDataSource source;
    private final Clock clock;
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    TerminalJdbcRepository(ValidatingDataSource source, Clock clock) {
        this.source = Objects.requireNonNull(source);
        this.clock = Objects.requireNonNull(clock);
    }

    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private static IllegalStateException rejected() { return new IllegalStateException("TERMINAL_JDBC_OPERATION_REJECTED"); }
    private static WriteResult none() { return new WriteResult(Outcome.NOT_STARTED, null, null); }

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
    private static Long optionalLong(ResultSet rs, String column) throws SQLException { long v = rs.getLong(column); return rs.wasNull() ? null : v; }
    private static Terminal map(ResultSet rs) throws SQLException {
        return new Terminal(requiredLong(rs, "id"), rs.getString("terminal_name"), rs.getString("token_hash"), rs.getInt("is_active") == 1,
                requiredLong(rs, "issued_at_epoch_ms"), requiredLong(rs, "expires_at_epoch_ms"), requiredLong(rs, "registered_by_staff_id"),
                optionalLong(rs, "revoked_at_epoch_ms"), optionalLong(rs, "revoked_by_staff_id"), requiredLong(rs, "version"));
    }
    private boolean authorized(Connection c, Intent intent) {
        var rows = query(c, TerminalJdbcSql.STAFF_LOCK, ps -> ps.setLong(1, intent.staffId()), rs -> {
            boolean ok = requiredLong(rs, "id") == intent.staffId() && rs.getInt("is_active") == 1
                    && requiredLong(rs, "auth_version") == intent.authVersion() && rs.getInt("must_change_password") == 0;
            StaffRole role = StaffRole.valueOf(rs.getString("role"));
            return ok && authorization.isAllowed(ActorType.STAFF, role, false, Permission.MANAGE_TERMINALS);
        });
        return rows.size() == 1 && rows.get(0);
    }
    private static void audit(Connection c, String operation, long staff, long terminalId, long ms) {
        update(c, TerminalJdbcSql.AUDIT, ms, staff, operation, Long.toString(terminalId));
    }

    /** Persists a READY plan. The plan is the only input; nothing else about the request is trusted. */
    WriteResult write(Plan plan) {
        if (plan == null || plan.decision() != Decision.READY || plan.intent() == null) return none();
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> apply(c, plan));
        } catch (SQLException | RuntimeException failure) { return new WriteResult(classify(failure), null, null); }
    }

    private WriteResult apply(Connection c, Plan plan) {
        Intent intent = plan.intent();
        if (!authorized(c, intent)) return none();
        Terminal locked = null;
        if (intent.operation() != Operation.REGISTER) {
            var rows = query(c, TerminalJdbcSql.TERMINAL_LOCK, ps -> ps.setLong(1, intent.terminalId()), TerminalJdbcRepository::map);
            if (rows.isEmpty()) return none();
            if (rows.size() != 1) throw rejected();
            locked = rows.get(0);
            if (!locked.equals(plan.previous())) return none();          // stale: another change got in first
        }
        long now = clock.instant().toEpochMilli();                          // sampled only after every lock is held
        if (now < plan.now() || now - plan.now() > MAX_PLAN_AGE_MS) return none();
        long staff = intent.staffId();
        switch (intent.operation()) {
            case REGISTER -> {
                update(c, TerminalJdbcSql.INSERT, intent.terminalName(), plan.newHash(), plan.now(), plan.expiresAt(), staff);
                var id = query(c, TerminalJdbcSql.LAST_ID, ps -> { }, rs -> rs.getLong(1));
                if (id.size() != 1 || id.get(0) <= 0) throw rejected();
                long terminalId = id.get(0);
                var created = query(c, TerminalJdbcSql.TERMINAL_LOCK, ps -> ps.setLong(1, terminalId), TerminalJdbcRepository::map);
                if (created.size() != 1) throw rejected();
                Terminal t = created.get(0);
                if (!t.active() || t.version() != 1 || !t.tokenHash().equals(plan.newHash()) || !t.terminalName().equals(intent.terminalName())
                        || t.issuedAtEpochMs() != plan.now() || t.expiresAtEpochMs() != plan.expiresAt() || t.registeredByStaffId() != staff) throw rejected();
                new QrAdminJdbc(c).insertInitialGuard(terminalId, plan.now());
                audit(c, "TERMINAL_REGISTER", staff, terminalId, plan.now());
                return new WriteResult(Outcome.COMMITTED, terminalId, 1L);
            }
            case REISSUE -> {
                if (!locked.active() || !locked.terminalName().equals(intent.terminalName())) return none();
                update(c, TerminalJdbcSql.REISSUE, plan.newHash(), plan.now(), plan.expiresAt(), plan.newVersion(), locked.id(), locked.version(), locked.tokenHash());
                audit(c, "TERMINAL_REISSUE", staff, locked.id(), plan.now());
                return new WriteResult(Outcome.COMMITTED, locked.id(), plan.newVersion());
            }
            case REVOKE -> {
                if (!locked.active()) return none();
                update(c, TerminalJdbcSql.REVOKE, plan.now(), staff, plan.newVersion(), locked.id(), locked.version(), locked.tokenHash());
                audit(c, "TERMINAL_REVOKE", staff, locked.id(), plan.now());
                return new WriteResult(Outcome.COMMITTED, locked.id(), plan.newVersion());
            }
        }
        throw rejected();
    }

    static Outcome classify(Throwable failure) {
        return switch (StaffJdbcRepository.classify(failure)) {
            case NOT_STARTED -> Outcome.NOT_STARTED;
            case ROLLED_BACK -> Outcome.ROLLED_BACK;
            default -> Outcome.UNKNOWN;
        };
    }
}
