package jp.jobridge.attendance.controller;

import java.time.*;
import java.util.Set;
import jakarta.servlet.http.*;
import jp.jobridge.attendance.dto.ReportPageView;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.service.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/** Read-only report adapter. No independent aggregation, export, persistence or fallback. */
@Controller
public final class ReportController {
    private static final Set<String> MONTHLY = Set.of("month", "startDate", "endDate");
    private static final Set<String> DAILY = Set.of("month", "startDate", "endDate", "userId");
    private final ReportQueryService reports;
    private final SessionService sessions;
    private final Clock clock;

    public ReportController(ReportQueryService reports, SessionService sessions, Clock clock) {
        this.reports = reports; this.sessions = sessions; this.clock = clock;
    }
    @GetMapping("/reports/monthly")
    String monthly(HttpServletRequest r, HttpServletResponse p, Model m) {
        return report(r,p,m,false);
    }
    @GetMapping("/reports/daily")
    String daily(HttpServletRequest r, HttpServletResponse p, Model m) {
        return report(r,p,m,true);
    }
    private String report(HttpServletRequest r, HttpServletResponse p, Model m, boolean individual) {
        p.setHeader("Cache-Control","no-store");
        p.setHeader("Referrer-Policy","no-referrer");
        m.addAttribute("individual",individual);
        ReportCriteria q;
        try { q = criteria(r,individual); }
        catch (RuntimeException invalid) { return failure(p,m,Status.INPUT_INVALID); }
        var actor = DashboardController.principal();
        var handle = SessionValidationFilter.handle(r);
        if (actor == null || sessions.validate(handle,actor,true) == null) {
            SessionValidationFilter.close(r,sessions);
            p.setStatus(401); m.addAttribute("errorCode","DENIED"); return "reports";
        }
        var result = reports.getPeriodReport(handle,actor,q);
        if (result.status() != Status.READY) {
            if (result.status() == Status.DENIED) SessionValidationFilter.close(r,sessions);
            return failure(p,m,result.status());
        }
        ReportPageView view;
        try { view = ReportPageView.from(result); }
        catch (RuntimeException invalid) { return failure(p,m,Status.INTERNAL_ERROR); }
        var session = sessions.validate(handle,actor,false);
        if (session == null || session.mustChangePassword()) {
            SessionValidationFilter.close(r,sessions);
            p.setStatus(401); m.addAttribute("errorCode","DENIED"); return "reports";
        }
        m.addAttribute("data",view);
        m.addAttribute("warning",session.warning());
        return "reports";
    }
    private ReportCriteria criteria(HttpServletRequest r, boolean individual) {
        var allowed = individual ? DAILY : MONTHLY;
        for (var e : r.getParameterMap().entrySet())
            if (!allowed.contains(e.getKey()) || e.getValue() == null || e.getValue().length != 1)
                throw invalid();
        Long id = null;
        if (individual) {
            String raw = r.getParameter("userId");
            if (raw == null || !raw.matches("[0-9]{1,19}")) throw invalid();
            id = Long.parseLong(raw);
            if (id <= 0) throw invalid();
        }
        String month = r.getParameter("month"), from = r.getParameter("startDate"), to = r.getParameter("endDate");
        if (month != null && (from != null || to != null) || (from == null) != (to == null)) throw invalid();
        if (from != null) return new ReportCriteria(date(from),date(to),id);
        if (month == null) return ReportCriteria.monthly(YearMonth.from(LocalDate.ofInstant(clock.instant(),DashboardController.JST)),id);
        if (!month.matches("[0-9]{4}-[0-9]{2}")) throw invalid();
        return ReportCriteria.monthly(YearMonth.parse(month),id);
    }
    private static LocalDate date(String raw) {
        if (raw == null || !raw.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid();
        return LocalDate.parse(raw);
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_REPORT_WEB_INPUT"); }
    private static String failure(HttpServletResponse p, Model m, Status status) {
        p.setStatus(switch (status) {
            case INPUT_INVALID -> 400;
            case NOT_FOUND -> 404;
            case DENIED -> 403;
            case UNAVAILABLE, CLOCK_INVALID -> 503;
            default -> 500;
        });
        m.addAttribute("errorCode",status.name());
        return "reports";
    }
}
