package jp.jobridge.attendance.service;

import java.time.Clock;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.model.SessionState;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.SessionPolicy;
import jp.jobridge.attendance.security.SessionPolicy.Result;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.UserRegistrationTokenStore;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.Permission;

public final class SessionService {
    public static final String ATTRIBUTE = SessionService.class.getName();
    private final StaffRepository staff;
    private final Clock clock;
    private final SessionPolicy policy = new SessionPolicy();

    public SessionService(StaffRepository staff, Clock clock) {
        this.staff = staff;
        this.clock = clock;
    }

    public Handle open(StaffPrincipal principal) {
        var now = clock.instant();
        return new Handle(new SessionState(principal.staffId(), principal.role(), principal.authVersion(),
                now, now, principal.mustChangePassword()));
    }

    public SessionStatus validate(Handle handle, StaffPrincipal principal, boolean extend) {
        if (handle == null) return null;
        synchronized (handle) {
            if (handle.state == null) return null;
            if (principal == null || principal.staffId() != handle.state.staffId()
                    || principal.role() != handle.state.role()
                    || principal.authVersion() != handle.state.authVersion()
                    || principal.mustChangePassword() != handle.state.mustChangePassword()
                    || !valid(policy.evaluate(handle.state, clock.instant()))) {
                handle.state = null;
                return null;
            }
        }
        StaffAccount account = null;
        try {
            if (staff != null) account = staff.findById(principal.staffId()).orElse(null);
        } catch (RuntimeException unavailable) {
            invalidate(handle);
        }
        synchronized (handle) {
            if (handle.state == null) return null;
            var now = clock.instant();
            Result time = policy.evaluate(handle.state, now);
            if (!valid(time) || policy.evaluateAccount(handle.state, account) != Result.ACTIVE) {
                handle.state = null;
                return null;
            }
            if (extend) handle.state = policy.recordActivity(handle.state, now, true);
            return new SessionStatus(!extend && time == Result.WARNING, handle.state.mustChangePassword());
        }
    }

    /** 一つのログインHandleに一つだけ関連付ける。DB読取はHandleロックの外。
     * StoreのメソッドはHandleロック中に呼ばない（逆順ロック防止）。 */
    public UserRegistrationTokenStore userTokens(Handle handle, StaffPrincipal principal) {
        if (principal == null || !new AuthorizationPolicy().isAllowed(ActorType.STAFF,
                principal.role(), principal.mustChangePassword(), Permission.MANAGE_USERS)
                || validate(handle, principal, false) == null) return null;
        synchronized (handle) {
            if (handle.state == null || !valid(policy.evaluate(handle.state, clock.instant()))) return null;
            if (handle.userTokens == null)
                handle.userTokens = new UserRegistrationTokenStore(this, handle, principal, clock);
            return handle.userTokens;
        }
    }

    /** Schedule store is isolated from user registration, one per login Handle. */
    ScheduleConfirmationStore scheduleTokens(Handle handle, StaffPrincipal principal) {
        if (principal == null || !new AuthorizationPolicy().isAllowed(ActorType.STAFF,
                principal.role(), principal.mustChangePassword(), Permission.MANAGE_SCHEDULES)
                || validate(handle, principal, false) == null) return null;
        synchronized (handle) {
            if (handle.state == null || !valid(policy.evaluate(handle.state, clock.instant()))) return null;
            if (handle.scheduleTokens == null)
                handle.scheduleTokens = new ScheduleConfirmationStore(this, handle, principal, clock);
            return handle.scheduleTokens;
        }
    }

    /** Attendance confirmation is independent of user and schedule stores. */
    AttendanceConfirmationStore attendanceTokens(Handle handle, StaffPrincipal principal, Permission permission) {
        if (permission != Permission.REGISTER_ATTENDANCE && permission != Permission.EDIT_ATTENDANCE
                && permission != Permission.DELETE_ATTENDANCE && permission != Permission.RESTORE_ATTENDANCE) return null;
        if (!AttendanceChangePolicy.allowed(principal, permission) || validate(handle, principal, false) == null) return null;
        synchronized (handle) {
            if (handle.state == null || !valid(policy.evaluate(handle.state, clock.instant()))) return null;
            if (handle.attendanceTokens == null)
                handle.attendanceTokens = new AttendanceConfirmationStore(this, handle, principal, clock);
            return handle.attendanceTokens;
        }
    }

    /** In-memory only, same existing lifetime check; locked staff reauthorization is Repository's duty. */
    boolean liveAttendanceHandle(Handle handle, StaffPrincipal actor, java.time.Instant now) {
        return liveScheduleHandle(handle, actor, now);
    }

    /** In-memory check only; never queries staff under a Repository transaction lock.
     * Locked staff reauthorization remains the Repository's responsibility. */
    boolean liveScheduleHandle(Handle handle, StaffPrincipal actor, java.time.Instant now) {
        if (handle == null || actor == null || now == null) return false;
        synchronized (handle) {
            return hasLiveHandle(handle, actor) && valid(policy.evaluate(handle.state, now));
        }
    }

    /** Storeが保持済みHandleの失効を検知するためのメモリ内判定のみ。
     * 有効期限・職員情報を確認するvalidateの代替ではない。 */
    public boolean hasLiveHandle(Handle handle, StaffPrincipal principal) {
        if (handle == null || principal == null) return false;
        synchronized (handle) {
            return handle.state != null && principal.staffId() == handle.state.staffId()
                    && principal.authVersion() == handle.state.authVersion()
                    && principal.role() == handle.state.role()
                    && principal.mustChangePassword() == handle.state.mustChangePassword();
        }
    }

    public void invalidate(Handle handle) {
        if (handle == null) return;
        synchronized (handle) {
            handle.state = null;
        }
    }

    private boolean valid(Result result) {
        return result == Result.ACTIVE || result == Result.WARNING;
    }

    public static final class Handle {
        private SessionState state;
        private UserRegistrationTokenStore userTokens;
        private ScheduleConfirmationStore scheduleTokens;
        private AttendanceConfirmationStore attendanceTokens;

        private Handle(SessionState state) {
            this.state = state;
        }
    }
}
