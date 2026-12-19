package jp.jobridge.attendance.config;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.repository.ReportRepository;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ReportCriteria;

/** QR-IMPL13 (slice 5): JDBC implementation candidate of {@link ReportRepository}. Read only, unwired.
 * One RR snapshot, bulk statements only. Every existing user exactly once (or the single requested user); all in-range attendance
 * including deleted rows; complete status history, base schedules and daily schedules (so "latest before the period" is always present). */
final class ReportJdbcRepository implements ReportRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    ReportJdbcRepository(ValidatingDataSource source) { this.source = Objects.requireNonNull(source); }

    @Override public Read read(StaffPrincipal actor, ReportCriteria criteria, LocalDate referenceDate, Instant requested) {
        if (!ReadModelJdbc.validActor(actor) || criteria == null || referenceDate == null || requested == null) return new Read(Status.INTERNAL_ERROR, List.of());
        try {
            return source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!ReadModelJdbc.authorized(c, actor, Permission.VIEW_REPORTS)) return new Read(Status.DENIED, List.of());
                var evidence = ReadModelJdbc.evidence(c, criteria.userId());
                var rows = ReadModelJdbc.range(c, criteria.from(), criteria.to(), criteria.userId());
                ReadModelJdbc.byDay(rows);                                   // rejects duplicate active rows
                var perUser = new java.util.HashMap<Long, List<Attendance>>();
                for (Attendance a : rows) {
                    if (!evidence.users().containsKey(a.userId())) throw ReadModelJdbc.rejected();
                    perUser.computeIfAbsent(a.userId(), k -> new ArrayList<>()).add(a);
                }
                var users = new ArrayList<UserEvidence>();
                for (var user : evidence.users().values())
                    users.add(new UserEvidence(user, evidence.h(user.id()), perUser.getOrDefault(user.id(), List.of()), evidence.b(user.id()), evidence.d(user.id())));
                return new Read(Status.READY, users);                         // empty only when the requested user definitively does not exist
            });
        } catch (java.sql.SQLException | RuntimeException failure) { return new Read(Status.UNAVAILABLE, List.of()); }
    }
}
