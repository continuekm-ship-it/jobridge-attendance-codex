package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.model.QrTerminalGuard.State;
import jp.jobridge.attendance.repository.QrGuardRepository.Reconciliation;
import jp.jobridge.attendance.service.QrGuardPolicy;

/** QR-IMPL04: administrator reconciliation evidence (read-only, under the transaction's locks) and the initial guard row.
 * Unwired. Evidence is deliberately conservative: anything not provably consistent is reported as false. */
final class QrAdminJdbc {
    @FunctionalInterface private interface Binder { void bind(PreparedStatement ps) throws SQLException; }
    @FunctionalInterface private interface Mapper<T> { T map(ResultSet rs) throws SQLException; }
    private final Connection c;

    QrAdminJdbc(Connection c) { this.c = c; }
    private static IllegalStateException rejected() { return new IllegalStateException("QR_ADMIN_JDBC_OPERATION_REJECTED"); }

    private <T> List<T> query(String sql, Binder bind, Mapper<T> mapper) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind.bind(ps);
            try (ResultSet rs = ps.executeQuery()) {
                var rows = new ArrayList<T>();
                while (rs.next()) rows.add(mapper.map(rs));
                return rows;
            }
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private void update(String sql, Object... values) {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                if (values[i] instanceof Long l) ps.setLong(i + 1, l);
                else if (values[i] instanceof String s) ps.setString(i + 1, s);
                else throw rejected();
            }
            if (ps.executeUpdate() != 1) throw rejected();
        } catch (SQLException | RuntimeException failure) { throw rejected(); }
    }
    private static long requiredLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column); if (rs.wasNull()) throw rejected(); return v;
    }
    private static Long optionalLong(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column); return rs.wasNull() ? null : v;
    }

    /** Locks the administrator row FIRST (staff -> terminal -> guard). True only for an active ADMIN with the same auth version. */
    boolean lockAdministrator(long staffId, long authVersion) {
        var rows = query(QrAdminSql.STAFF_LOCK, ps -> ps.setLong(1, staffId), rs ->
                "ADMIN".equals(rs.getString("role")) && rs.getInt("is_active") == 1 && requiredLong(rs, "auth_version") == authVersion
                        && requiredLong(rs, "id") == staffId);
        return rows.size() == 1 && rows.get(0);
    }

    private record Result(String code, String type, Long user, Long attendance, Long actualS, long processed) {}

    /** Evidence derived from the locked rows. Never grants anything by itself; QrGuardService still checks complete(). */
    Reconciliation evaluate(QrTerminalGuard g, long terminalId, long staffId, boolean authorized, boolean drained, boolean reasonRecorded) {
        boolean resolved, attendance, scan;
        if (g.pendingRequestHash() == null) {
            resolved = attendance = scan = true; // nothing pending (e.g. INITIAL): nothing to prove
        } else {
            long since = g.pendingSinceEpochMs();
            List<Result> results = query(QrAdminSql.PENDING_RESULT, ps -> { ps.setLong(1, terminalId); ps.setString(2, g.pendingRequestHash()); },
                    rs -> new Result(rs.getString("result_code"), rs.getString("result_type"), optionalLong(rs, "user_id"),
                            optionalLong(rs, "attendance_id"), optionalLong(rs, "actual_at_epoch_s"), requiredLong(rs, "processed_at_epoch_ms")));
            boolean hasResult = results.size() == 1;
            boolean stateOk = results.size() <= 1 && switch (g.state()) {
                case RESULT_READY -> hasResult;               // atomic TX-B: a result row must exist
                case RESERVED, PROCESSING -> !hasResult;       // TX-B never committed: no result row
                case BLOCKED -> true;
                case READY -> false;
            };
            boolean noWrites = query(QrAdminSql.ATTENDANCE_SINCE, ps -> { ps.setLong(1, terminalId); ps.setLong(2, since); }, rs -> rs.getLong(1)).isEmpty();
            boolean noScan = query(QrAdminSql.SCAN_SINCE, ps -> ps.setLong(1, since), rs -> rs.getLong(1)).isEmpty();
            if (!hasResult) {
                resolved = stateOk; attendance = noWrites; scan = noScan; // never saved: must have left no trace
            } else {
                Result r = results.get(0);
                resolved = stateOk && r.processed() >= since;
                if ("SUCCESS".equals(r.code())) {
                    attendance = successAttendance(r, terminalId);
                    scan = r.user() != null && r.actualS() != null && scanAtLeast(r.user(), r.actualS() * 1000);
                } else { attendance = noWrites; scan = noScan; } // a refusal must not have written anything
            }
        }
        boolean audit = auditPresent(g, terminalId);
        return new Reconciliation(staffId, g.version(), authorized, drained, resolved, attendance, scan, audit, reasonRecorded);
    }

    private boolean successAttendance(Result r, long terminalId) {
        if (r.attendance() == null || r.user() == null || r.actualS() == null || r.type() == null) return false;
        var rows = query(QrAdminSql.ATTENDANCE_BY_ID, ps -> ps.setLong(1, r.attendance()), rs -> {
            Long start = optionalLong(rs, "actual_start_at_epoch_s"), end = optionalLong(rs, "actual_end_at_epoch_s");
            Long actual = "CHECK_IN".equals(r.type()) ? start : end;
            return requiredLong(rs, "user_id") == r.user() && requiredLong(rs, "terminal_id") == terminalId && r.actualS().equals(actual);
        });
        return rows.size() == 1 && rows.get(0);
    }
    private boolean scanAtLeast(long userId, long epochMs) {
        var rows = query(QrAdminSql.SCAN_BY_USER, ps -> ps.setLong(1, userId), rs -> requiredLong(rs, "last_success_at_epoch_ms"));
        return rows.size() == 1 && rows.get(0) >= epochMs;
    }
    private boolean auditPresent(QrTerminalGuard g, long terminalId) {
        String operation = switch (g.state()) {
            case RESERVED -> "QR_GUARD_RESERVED";
            case PROCESSING -> "QR_GUARD_PROCESSING";
            case RESULT_READY -> "QR_GUARD_RESULT_READY";
            case BLOCKED -> g.pendingRequestHash() == null && g.stopReason() == QrTerminalGuard.Reason.INITIAL ? "QR_GUARD_INITIALIZED" : null;
            case READY -> null;
        };
        if (operation == null) return false;
        return !query(QrAdminSql.AUDIT_AT, ps -> { ps.setString(1, operation); ps.setString(2, Long.toString(terminalId)); ps.setLong(3, g.updatedAtEpochMs()); },
                rs -> rs.getLong(1)).isEmpty();
    }

    /** Called inside the registration transaction (stage 3 adapter), after the terminal row is inserted.
     * Missing guard row means DENY, so a new terminal always starts BLOCKED/INITIAL, version 1, with an audit row. */
    void insertInitialGuard(long terminalId, long now) {
        if (terminalId <= 0 || now < 0) throw rejected();
        update(QrAdminSql.GUARD_INSERT_INITIAL, terminalId, now);
        update(QrAdminSql.AUDIT_INITIALIZED, now, Long.toString(terminalId));
    }
    void auditReconciled(long now, long staffId, long terminalId, String reasonCode) {
        update(QrAdminSql.AUDIT_RECONCILED, now, staffId, Long.toString(terminalId), reasonCode);
    }
}
