package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.AttendanceQueryRepository.Candidate;
import jp.jobridge.attendance.repository.ReportRepository.UserEvidence;
import jp.jobridge.attendance.service.DailyTargetResolver.*;
import jp.jobridge.attendance.service.DailyAttendanceCounter.*;

/** Pure report projection. Reuses the IMP-06 projection for non-future days and
 * the existing AGG-01..14 accumulator. No search pagination, DB or authorization. */
public final class DailyReportAssembler {
    private final AttendanceQueryAssembler projection = new AttendanceQueryAssembler();
    private final DailyTargetResolver targets = new DailyTargetResolver();
    private final ScheduleResolver schedules = new ScheduleResolver();
    private final AttendanceAggregationService aggregation = new AttendanceAggregationService();
    private final DailyAttendanceCounter counter = new DailyAttendanceCounter();

    public ReportSnapshot assemble(ReportCriteria q, LocalDate reference, Instant obtainedAt,
                                   List<UserEvidence> evidence) {
        Objects.requireNonNull(q); Objects.requireNonNull(obtainedAt); Objects.requireNonNull(evidence);
        AttendanceCalculator.requireDate(reference);
        if (q.userId() != null && evidence.size() != 1) throw invalid();
        var users = new TreeMap<Long, User>();
        var entries = new ArrayList<Entry>();
        var daily = new ArrayList<DailyReportRow>();
        Set<Long> attendanceIds = new HashSet<>(), historyIds = new HashSet<>(), baseIds = new HashSet<>(), dailyIds = new HashSet<>();
        for (UserEvidence e : evidence) {
            User u = e.user();
            if (users.putIfAbsent(u.id(), u) != null || q.userId() != null && q.userId() != u.id()) throw invalid();
            for (var h : e.histories()) if (h.userId() != u.id() || !historyIds.add(h.id())) throw invalid();
            Set<LocalDate> baseDates = new HashSet<>(), dailyDates = new HashSet<>();
            for (var b : e.bases()) if (b.userId() != u.id() || !baseIds.add(b.id()) || !baseDates.add(b.effectiveFromDate())) throw invalid();
            for (var d : e.dailies()) if (d.userId() != u.id() || !dailyIds.add(d.id()) || !dailyDates.add(d.scheduleDate())) throw invalid();
            Map<LocalDate, List<Attendance>> byDate = new HashMap<>();
            for (Attendance a : e.attendances()) {
                if (a.userId() != u.id() || !q.contains(a.attendanceDate()) || !attendanceIds.add(a.id())) throw invalid();
                byDate.computeIfAbsent(a.attendanceDate(), ignored -> new ArrayList<>()).add(a);
            }
            for (LocalDate date = q.from(); ; date = date.plusDays(1)) {
                var rows = byDate.getOrDefault(date, List.of());
                Entry entry; AttendanceSearchRow view;
                if (date.isAfter(reference)) {
                    var refs = rows.stream().map(a -> new AttendanceRef(a.id(), a.userId(), a.attendanceDate(), a.isDeleted())).toList();
                    var t = targets.resolve(new CurrentUser(u.id(),u.status(),u.enrollmentStartDate(),u.enrollmentEndDate()), date, reference, e.histories(), refs);
                    entry = new Entry(t, null); view = null;
                } else {
                    var p = projection.project(new Candidate(u,date,e.histories(),rows,e.bases(),e.dailies()),reference);
                    entry = p.entry(); view = p.row();
                }
                entries.add(entry);
                if (q.userId() != null) {
                    var t = entry.target();
                    var plan = entry.attendance() != null ? null : view != null && view.referenceSchedule() != null
                            ? view.referenceSchedule() : schedules.resolve(u.id(),date,e.bases(),e.dailies());
                    daily.add(new DailyReportRow(u.id(),u.name(),date,t.decision(),t.basis(),t.reasons(),view,plan));
                }
                if (date.equals(q.to())) break;
            }
        }
        var result = aggregation.aggregate(q.from(),q.to(),reference,entries);
        var summaries = result.users().stream().map(a -> new ReportSnapshot.UserSummary(a.userId(),users.get(a.userId()).name(),a.metrics())).toList();
        var counts = q.singleDay() && !q.from().isAfter(reference) ? counter.count(q.from(),reference,entries) : null;
        return new ReportSnapshot(Status.READY,q,reference,obtainedAt,result,summaries,daily,counts);
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_REPORT_EVIDENCE"); }
}
