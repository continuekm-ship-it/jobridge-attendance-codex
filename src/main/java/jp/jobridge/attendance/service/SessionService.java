package jp.jobridge.attendance.service;

import java.time.Clock;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.model.SessionState;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.SessionPolicy;
import jp.jobridge.attendance.security.SessionPolicy.Result;
import jp.jobridge.attendance.security.StaffPrincipal;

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

        private Handle(SessionState state) {
            this.state = state;
        }
    }
}
