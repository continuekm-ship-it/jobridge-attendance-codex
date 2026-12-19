package jp.jobridge.attendance.config;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Consumer;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.repository.AttendanceQueryRepository;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceQueryCondition;

/** QR-IMPL13 (slice 4): JDBC implementation candidate of {@link AttendanceQueryRepository}. Read only, unwired.
 * One RR snapshot (the staff re-authorization is the first statement), bulk statements only, no locks, no writes.
 * Candidates are collected inside the snapshot and delivered to the sink on the caller thread after the connection is returned,
 * in date DESC, kana (NULL last) ASC, user id ASC order, each exactly once. Filters other than the optional user are applied by the assembler. */
final class AttendanceQueryJdbcRepository implements AttendanceQueryRepository {
    private static final int TX_TIMEOUT_SECONDS = 5;
    private final ValidatingDataSource source;
    AttendanceQueryJdbcRepository(ValidatingDataSource source) { this.source = Objects.requireNonNull(source); }

    private static final Comparator<Candidate> ORDER = Comparator.comparing(Candidate::date, Comparator.reverseOrder())
            .thenComparing(c -> c.user().nameKana(), Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(c -> c.user().id());

    private record Collected(Status status, List<Candidate> candidates, Long pastIncomplete) {}

    @Override public Status search(StaffPrincipal actor, AttendanceQueryCondition condition, LocalDate referenceDate, Instant requested, Consumer<Candidate> sink) {
        if (!ReadModelJdbc.validActor(actor) || condition == null || referenceDate == null || requested == null || sink == null) return Status.INTERNAL_ERROR;
        Collected got;
        try {
            got = source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!ReadModelJdbc.authorized(c, actor, Permission.VIEW_ATTENDANCE)) return new Collected(Status.DENIED, List.of(), null);
                return new Collected(Status.READY, candidates(c, condition, referenceDate), null);
            });
        } catch (java.sql.SQLException | RuntimeException failure) { return Status.UNAVAILABLE; }
        if (got.status() != Status.READY) return got.status();
        for (Candidate candidate : got.candidates()) sink.accept(candidate);   // connection already returned
        return Status.READY;
    }

    @Override public DashboardRead dashboard(StaffPrincipal actor, LocalDate referenceDate, Instant requested, Consumer<Candidate> sink) {
        if (!ReadModelJdbc.validActor(actor) || referenceDate == null || requested == null || sink == null) return new DashboardRead(Status.INTERNAL_ERROR, null);
        Collected got;
        try {
            got = source.inTransaction(TX_TIMEOUT_SECONDS, c -> {
                if (!ReadModelJdbc.authorized(c, actor, Permission.VIEW_ATTENDANCE)) return new Collected(Status.DENIED, List.of(), null);
                var today = candidates(c, AttendanceQueryCondition.day(referenceDate, 1), referenceDate);
                var counts = ReadModelJdbc.query(c, ReadModelJdbcSql.incompleteCount(false), ps -> ps.setString(1, referenceDate.toString()), rs -> rs.getLong(1));
                if (counts.size() != 1 || counts.get(0) < 0) throw ReadModelJdbc.rejected();
                return new Collected(Status.READY, today, counts.get(0));
            });
        } catch (java.sql.SQLException | RuntimeException failure) { return new DashboardRead(Status.UNAVAILABLE, null); }
        if (got.status() != Status.READY) return new DashboardRead(got.status(), null);
        for (Candidate candidate : got.candidates()) sink.accept(candidate);
        return new DashboardRead(Status.READY, got.pastIncomplete());
    }

    private List<Candidate> candidates(java.sql.Connection c, AttendanceQueryCondition q, LocalDate reference) {
        Long userId = q.userId();
        var evidence = ReadModelJdbc.evidence(c, userId);
        var out = new ArrayList<Candidate>();
        if (q.mode() == AttendanceQueryCondition.Mode.INCOMPLETE) {
            var pairs = ReadModelJdbc.query(c, ReadModelJdbcSql.incomplete(userId != null), ps -> { ps.setString(1, reference.toString()); if (userId != null) ps.setLong(2, userId); },
                    rs -> new ReadModelJdbc.Day(ReadModelJdbc.requiredLong(rs, "user_id"), LocalDate.parse(rs.getString("attendance_date"))));
            if (pairs.isEmpty()) return List.of();
            var dates = new TreeSet<LocalDate>(); pairs.forEach(p -> dates.add(p.date()));
            var days = ReadModelJdbc.byDay(ReadModelJdbc.range(c, dates.first(), dates.last(), userId));
            for (var pair : pairs) {
                var rows = days.get(pair);
                var user = evidence.users().get(pair.userId());
                if (rows == null || user == null || rows.stream().noneMatch(a -> !a.isDeleted())) throw ReadModelJdbc.rejected();
                out.add(new Candidate(user, pair.date(), evidence.h(user.id()), rows, evidence.b(user.id()), evidence.d(user.id())));
            }
        } else {
            LocalDate from = q.criteria().startDate(), to = q.criteria().endDate();
            var days = ReadModelJdbc.byDay(ReadModelJdbc.range(c, from, to, userId));
            if (q.singleDay()) {
                for (var user : evidence.users().values())     // every relevant user, with or without an active row
                    out.add(new Candidate(user, from, evidence.h(user.id()), days.getOrDefault(new ReadModelJdbc.Day(user.id(), from), List.of()),
                            evidence.b(user.id()), evidence.d(user.id())));
            } else {
                for (Map.Entry<ReadModelJdbc.Day, List<Attendance>> e : days.entrySet()) {
                    if (e.getValue().stream().allMatch(Attendance::isDeleted)) continue;   // a deleted row alone is not a candidate
                    var user = evidence.users().get(e.getKey().userId());
                    if (user == null) throw ReadModelJdbc.rejected();
                    out.add(new Candidate(user, e.getKey().date(), evidence.h(user.id()), e.getValue(), evidence.b(user.id()), evidence.d(user.id())));
                }
            }
        }
        out.sort(ORDER);
        return out;
    }
}
