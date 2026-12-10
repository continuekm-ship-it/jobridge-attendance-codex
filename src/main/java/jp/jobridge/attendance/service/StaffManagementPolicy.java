package jp.jobridge.attendance.service;

import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.model.StaffRole;

/** Pure decision only; callers must authorize and serialize updates in a transaction. */
public final class StaffManagementPolicy {
    public enum Result { ALLOWED, NO_CHANGE, LAST_ADMIN_PROTECTED, VERSION_CONFLICT, INVALID_STATE }

    private boolean validCount(StaffAccount target, long count) {
        return target != null && count >= 0
                && (!(target.active() && target.role() == StaffRole.ADMIN) || count >= 1);
    }

    public Result canChangeRole(StaffAccount target, StaffRole newRole, long activeAdminCount) {
        if (!validCount(target, activeAdminCount) || newRole == null) return Result.INVALID_STATE;
        if (target.role() == newRole) return Result.NO_CHANGE;
        if (target.active() && target.role() == StaffRole.ADMIN && activeAdminCount == 1)
            return Result.LAST_ADMIN_PROTECTED;
        return Result.ALLOWED;
    }

    public Result canDeactivate(StaffAccount target, long activeAdminCount) {
        if (!validCount(target, activeAdminCount)) return Result.INVALID_STATE;
        if (!target.active()) return Result.NO_CHANGE;
        if (target.role() == StaffRole.ADMIN && activeAdminCount == 1) return Result.LAST_ADMIN_PROTECTED;
        return Result.ALLOWED;
    }

    public Result canReactivate(StaffAccount target) {
        if (target == null) return Result.INVALID_STATE;
        return target.active() ? Result.NO_CHANGE : Result.ALLOWED;
    }

    public Result checkVersion(long expected, long actual) {
        if (expected < 1 || actual < 1) return Result.INVALID_STATE;
        return expected == actual ? Result.ALLOWED : Result.VERSION_CONFLICT;
    }
}
