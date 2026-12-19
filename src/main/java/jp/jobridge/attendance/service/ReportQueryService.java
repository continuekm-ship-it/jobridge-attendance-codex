package jp.jobridge.attendance.service;

import java.time.*;
import java.util.Objects;
import jp.jobridge.attendance.dto.ReportSnapshot;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.repository.ReportRepository;
import jp.jobridge.attendance.security.*;

/** DB-independent read service; deliberately no Spring bean or fallback repository. */
public final class ReportQueryService {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final ReportRepository repository;
    private final SessionService sessions;
    private final Clock clock;
    private final DailyReportAssembler assembler = new DailyReportAssembler();
    public ReportQueryService(ReportRepository repository, SessionService sessions, Clock clock) {
        this.repository = repository; this.sessions = Objects.requireNonNull(sessions); this.clock = Objects.requireNonNull(clock);
    }
    public boolean available() { return repository != null; }
    private boolean authorized(SessionService.Handle h, StaffPrincipal a) {
        return a != null && a.staffId() > 0 && a.authVersion() > 0
                && new AuthorizationPolicy().isAllowed(ActorType.STAFF,a.role(),a.mustChangePassword(),Permission.VIEW_REPORTS)
                && sessions.validate(h,a,false) != null;
    }
    public ReportSnapshot getPeriodReport(SessionService.Handle h, StaffPrincipal a, ReportCriteria q) {
        try {
            if (!authorized(h,a)) return ReportSnapshot.failure(Status.DENIED);
            if (q == null) return ReportSnapshot.failure(Status.INPUT_INVALID);
            if (!available()) return ReportSnapshot.failure(Status.UNAVAILABLE);
            Instant requested = clock.instant(); LocalDate reference = LocalDate.ofInstant(requested,JST);
            var read = Objects.requireNonNull(repository.read(a,q,reference,requested));
            Instant obtained = clock.instant();
            if (!authorized(h,a)) return ReportSnapshot.failure(Status.DENIED);
            if (obtained.isBefore(requested)) return ReportSnapshot.failure(Status.CLOCK_INVALID);
            if (read.status() != Status.READY) return ReportSnapshot.failure(read.status());
            if (q.userId() != null && read.users().isEmpty()) return ReportSnapshot.failure(Status.INPUT_INVALID);
            var result = assembler.assemble(q,reference,obtained,read.users());
            if (!authorized(h,a)) return ReportSnapshot.failure(Status.DENIED);
            if (clock.instant().isBefore(obtained)) return ReportSnapshot.failure(Status.CLOCK_INVALID);
            return result;
        } catch (RuntimeException ex) { return ReportSnapshot.failure(Status.INTERNAL_ERROR); }
    }
}
