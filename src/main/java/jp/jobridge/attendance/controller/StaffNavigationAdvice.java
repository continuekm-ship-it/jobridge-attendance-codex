package jp.jobridge.attendance.controller;

import jp.jobridge.attendance.security.*;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** Common staff menu (design 05 section 8: login -> dashboard -> common menu). Reads only the logged-in principal; no repository or DB call.
 * A link is shown only when the role is allowed to open the page. The menu is hidden for terminals, logged-out visitors and a forced password change. */
@ControllerAdvice
public final class StaffNavigationAdvice {
    public record Nav(boolean show, boolean attendance, boolean users, boolean reports, boolean operations, boolean staff, boolean settings, boolean logs) {
        static final Nav HIDDEN = new Nav(false, false, false, false, false, false, false, false);
    }

    @ModelAttribute("nav")
    public Nav nav() {
        var a = DashboardController.principal();
        if (a == null || a.mustChangePassword()) return Nav.HIDDEN;
        var policy = new AuthorizationPolicy();
        boolean att = allowed(policy, a, Permission.VIEW_ATTENDANCE);
        return new Nav(true, att, allowed(policy, a, Permission.MANAGE_USERS), allowed(policy, a, Permission.VIEW_REPORTS),
                allowed(policy, a, Permission.VIEW_BACKUPS), allowed(policy, a, Permission.LIST_STAFF),
                allowed(policy, a, Permission.MANAGE_SETTINGS), allowed(policy, a, Permission.VIEW_OPERATION_LOGS));
    }

    private static boolean allowed(AuthorizationPolicy policy, StaffPrincipal a, Permission permission) {
        return policy.isAllowed(ActorType.STAFF, a.role(), a.mustChangePassword(), permission);
    }
}
