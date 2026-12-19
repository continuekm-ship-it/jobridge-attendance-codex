package jp.jobridge.attendance.controller;

import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.service.operations.OperationsService;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** No repository read; unavailable authorized page conveys explicit 503. */
@ControllerAdvice(assignableTypes=DashboardController.class)
public final class OperationsNavigationAdvice {
    @ModelAttribute("canViewOperations") public boolean canViewOperations(){
        return OperationsService.permitted(DashboardController.principal(),Permission.VIEW_BACKUPS);
    }
}
