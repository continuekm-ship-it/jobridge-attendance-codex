package jp.jobridge.attendance.controller;

import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.ReportQueryService;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Show the report link only for an available, permitted report feature. No repository calls. */
@ControllerAdvice(assignableTypes={DashboardController.class, AttendanceController.class})
public final class ReportNavigationAdvice {
    private final ReportQueryService reports;
    public ReportNavigationAdvice(ReportQueryService reports) { this.reports=reports; }

    @ModelAttribute("canViewReports")
    public boolean canViewReports() {
        var a=DashboardController.principal();
        return reports.available() && a!=null
            && new AuthorizationPolicy().isAllowed(ActorType.STAFF,a.role(),a.mustChangePassword(),Permission.VIEW_REPORTS);
    }
}
