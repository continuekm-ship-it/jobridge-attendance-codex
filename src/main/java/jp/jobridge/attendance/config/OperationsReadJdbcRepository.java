package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.Actor;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.Result;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.Subject;

/** QR-IMPL14 (slice 6b): read-only JDBC candidate of {@link OperationsReadRepository}. Unwired.
 * - settings: the single NOTIFICATION_SOUND row. An absent / malformed row is UNAVAILABLE (never defaulted). trustedAt is supplied by the caller's
 *   independent clock/safety source (null supplier = change is not offered).
 * - audit: only fixed categories cross the boundary; details, source address and free text are never selected. Unknown codes -> OTHER_REDACTED.
 *   Rows whose actor cannot be represented (neither SYSTEM without id nor STAFF/TERMINAL with id) are excluded by SQL, deterministically.
 * - backups: history rows only (no file name / size / hash). Storage and restore verification and startup evidence cannot be established from the
 *   database, so they are reported as not verified / absent (fail closed). */
final class OperationsReadJdbcRepository implements OperationsReadRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    private final Supplier<Instant> trustedTime;
    OperationsReadJdbcRepository(ValidatingDataSource source, Supplier<Instant> trustedTime) {
        this.source = Objects.requireNonNull(source);
        this.trustedTime = trustedTime == null ? () -> null : trustedTime;
    }

    private static boolean valid(StaffPrincipal a, Instant requested) {
        try { return a != null && a.staffId() > 0 && a.authVersion() > 0 && requested != null && requested.toEpochMilli() >= 0; }
        catch (ArithmeticException invalid) { return false; }
    }
    private static <T> Read<T> unavailable() { return new Read<>(State.UNAVAILABLE, null); }
    private static <T> Read<T> denied() { return new Read<>(State.DENIED, null); }

    @Override public Read<Setting> settings(StaffPrincipal actor, Instant requested) {
        if (!valid(actor, requested)) return denied();
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!ReadModelJdbc.authorized(c, actor, Permission.MANAGE_SETTINGS)) return denied();
                var rows = ReadModelJdbc.query(c, OperationsJdbcSql.SETTING_READ, ps -> ps.setString(1, OperationsJdbcSql.KEY),
                        rs -> new Object[] {rs.getString("value"), ReadModelJdbc.requiredLong(rs, "version")});
                if (rows.size() != 1) return unavailable();
                String value = (String) rows.get(0)[0]; long version = (Long) rows.get(0)[1];
                if ((!"true".equals(value) && !"false".equals(value)) || version <= 0) return unavailable();
                Instant trusted = trustedTime.get();
                return new Read<>(State.READY, new Setting("true".equals(value), version, trusted));
            });
        } catch (SQLException | RuntimeException failure) { return unavailable(); }
    }

    @Override public Read<AuditPage> audit(StaffPrincipal actor, AuditQuery query, Instant requested) {
        if (!valid(actor, requested) || query == null) return denied();
        long from, until;
        try {
            from = query.from().atStartOfDay(JST).toInstant().toEpochMilli();
            until = query.through().plusDays(1).atStartOfDay(JST).toInstant().toEpochMilli();
        } catch (RuntimeException invalid) { return unavailable(); }
        if (from < 0 || until <= from) return unavailable();
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!ReadModelJdbc.authorized(c, actor, Permission.VIEW_OPERATION_LOGS)) return denied();
                boolean byResult = query.result() != null;
                var rows = new ArrayList<AuditRow>();
                boolean more = false;
                try (PreparedStatement ps = c.prepareStatement(byResult ? OperationsJdbcSql.AUDIT_BY_RESULT : OperationsJdbcSql.AUDIT_ALL)) {
                    ps.setLong(1, from); ps.setLong(2, until);
                    if (byResult) ps.setString(3, query.result().name());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            AuditRow row = map(rs);
                            if (query.kind() != null && row.kind() != query.kind()) continue;
                            if (rows.size() == LIMIT) { more = true; break; }
                            rows.add(row);
                        }
                    }
                } catch (SQLException failure) { throw ReadModelJdbc.rejected(); }
                return new Read<>(State.READY, new AuditPage(rows, more));
            });
        } catch (SQLException | RuntimeException failure) { return unavailable(); }
    }

    private static AuditRow map(ResultSet rs) throws SQLException {
        long id = ReadModelJdbc.requiredLong(rs, "id");
        long at = ReadModelJdbc.requiredLong(rs, "operated_at_epoch_ms");
        String actorType = rs.getString("actor_type"); Long actorId = ReadModelJdbc.optionalLong(rs, "actor_id");
        Actor actor = switch (actorType) {
            case "SYSTEM" -> new Actor(Subject.SYSTEM, null);
            case "STAFF" -> new Actor(Subject.STAFF, actorId);
            case "TERMINAL" -> new Actor(Subject.TERMINAL, actorId);
            default -> throw ReadModelJdbc.rejected();
        };
        Result result = Result.valueOf(rs.getString("result"));
        String target = rs.getString("target_id");
        Long targetId = target != null && target.matches("[1-9][0-9]{0,17}") ? Long.parseLong(target) : null;
        return new AuditRow(id, Instant.ofEpochMilli(at), actor, kind(rs.getString("operation_type"), rs.getString("target_type")), result, targetId);
    }
    /** Explicit vocabulary map; anything not listed is OTHER_REDACTED (never raw text). */
    static AuditKind kind(String operation, String target) {
        if (operation == null) return AuditKind.OTHER_REDACTED;
        if (operation.equals("LOGIN") || operation.equals("LOGOUT") || operation.equals("PASSWORD_CHANGE") || operation.startsWith("AUTH_")) return AuditKind.AUTHENTICATION;
        if (operation.startsWith("QR_")) return AuditKind.QR;
        if (operation.equals("SETTINGS_CHANGE")) return AuditKind.SETTINGS;
        if (operation.startsWith("BACKUP_")) return AuditKind.BACKUP;
        if (operation.startsWith("RECOVERY_")) return AuditKind.RECOVERY;
        if (target == null) return AuditKind.OTHER_REDACTED;
        return switch (target) {
            case "STAFF" -> operation.startsWith("STAFF_") ? AuditKind.STAFF : AuditKind.OTHER_REDACTED;
            case "USER" -> operation.startsWith("USER_") ? AuditKind.USER : AuditKind.OTHER_REDACTED;
            case "SCHEDULE" -> operation.startsWith("SCHEDULE_") ? AuditKind.SCHEDULE : AuditKind.OTHER_REDACTED;
            case "ATTENDANCE" -> operation.startsWith("ATTENDANCE_") ? AuditKind.ATTENDANCE : AuditKind.OTHER_REDACTED;
            case "TERMINAL" -> operation.startsWith("TERMINAL_") ? AuditKind.TERMINAL : AuditKind.OTHER_REDACTED;
            default -> AuditKind.OTHER_REDACTED;
        };
    }

    @Override public Read<BackupPage> backups(StaffPrincipal actor, Instant requested) {
        if (!valid(actor, requested)) return denied();
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!ReadModelJdbc.authorized(c, actor, Permission.VIEW_BACKUPS)) return denied();
                var all = ReadModelJdbc.query(c, OperationsJdbcSql.BACKUP_LIST, ps -> { }, rs -> {
                    Mode mode = Mode.valueOf(rs.getString("execution_type"));
                    Long staff = ReadModelJdbc.optionalLong(rs, "executed_by_staff_id");
                    if (mode == Mode.AUTO ? staff != null : staff == null || staff <= 0) throw ReadModelJdbc.rejected();
                    Long finished = ReadModelJdbc.optionalLong(rs, "finished_at_epoch_ms");
                    return new BackupRow(ReadModelJdbc.requiredLong(rs, "id"), mode, staff, Instant.ofEpochMilli(ReadModelJdbc.requiredLong(rs, "started_at_epoch_ms")),
                            finished == null ? null : Instant.ofEpochMilli(finished), HistoryResult.valueOf(rs.getString("result")), false, false);
                });
                boolean more = all.size() > LIMIT;
                List<BackupRow> rows = more ? all.subList(0, LIMIT) : all;
                return new Read<>(State.READY, new BackupPage(rows, more, null, null, null, null, false));
            });
        } catch (SQLException | RuntimeException failure) { return unavailable(); }
    }
}
