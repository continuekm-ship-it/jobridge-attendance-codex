package jp.jobridge.attendance.security;

import jp.jobridge.attendance.model.StaffRole;

/** Pure permission decision; identity, session and feature gates are separate. */
public final class AuthorizationPolicy {
    public boolean isAllowed(ActorType actor, StaffRole role,
            boolean mustChangePassword, Permission permission) {
        if (actor == null || permission == null) return false;
        if (actor == ActorType.ANONYMOUS || actor == ActorType.TERMINAL) {
            if (role != null || mustChangePassword) return false;
            return actor == ActorType.ANONYMOUS ? permission == Permission.LOGIN
                    : permission == Permission.QR_PUNCH;
        }
        if (actor != ActorType.STAFF || role == null) return false;
        if (mustChangePassword) {
            return switch (permission) {
                case LOGOUT, CHANGE_OWN_PASSWORD, SESSION_STATUS, SESSION_CONTINUE -> true;
                default -> false;
            };
        }
        return switch (permission) {
            case LOGOUT, CHANGE_OWN_PASSWORD, SESSION_STATUS, SESSION_CONTINUE,
                 VIEW_ATTENDANCE, REGISTER_ATTENDANCE, EDIT_ATTENDANCE, DELETE_ATTENDANCE,
                 MANAGE_USERS, MANAGE_USER_QR, MANAGE_SCHEDULES, VIEW_REPORTS, EXPORT_EXCEL,
                 VIEW_ATTENDANCE_HISTORY, VIEW_BACKUPS, MANUAL_BACKUP, UPDATE_MANAGED_EXCEL ->
                    role == StaffRole.ADMIN || role == StaffRole.STAFF;
            case RESTORE_ATTENDANCE, LIST_STAFF, CREATE_STAFF, EDIT_STAFF, DEACTIVATE_STAFF,
                 REACTIVATE_STAFF, RESET_STAFF_PASSWORD, MANAGE_SETTINGS, MANAGE_TERMINALS,
                 VIEW_OPERATION_LOGS -> role == StaffRole.ADMIN;
            default -> false;
        };
    }
}
