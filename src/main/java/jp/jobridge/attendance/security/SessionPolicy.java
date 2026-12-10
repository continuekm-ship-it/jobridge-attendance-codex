package jp.jobridge.attendance.security;

import java.time.Duration;
import java.time.Instant;
import jp.jobridge.attendance.model.SessionState;
import jp.jobridge.attendance.model.StaffAccount;

public final class SessionPolicy {
    public enum Result { ACTIVE, WARNING, IDLE_EXPIRED, ABSOLUTE_EXPIRED,
        ACCOUNT_DISABLED, AUTH_VERSION_CHANGED, ACCOUNT_MISMATCH, INVALID_STATE }
    public static final Duration WARNING_AFTER = Duration.ofMinutes(9);
    public static final Duration IDLE_TIMEOUT = Duration.ofMinutes(10);
    public static final Duration ABSOLUTE_TIMEOUT = Duration.ofHours(12);

    public Result evaluate(SessionState session, Instant now) {
        if (session == null || now == null || now.isBefore(session.lastActivityAt()))
            return Result.INVALID_STATE;
        Duration age = Duration.between(session.authenticatedAt(), now);
        Duration idle = Duration.between(session.lastActivityAt(), now);
        if (age.compareTo(ABSOLUTE_TIMEOUT) >= 0) return Result.ABSOLUTE_EXPIRED;
        if (idle.compareTo(IDLE_TIMEOUT) >= 0) return Result.IDLE_EXPIRED;
        return idle.compareTo(WARNING_AFTER) >= 0 ? Result.WARNING : Result.ACTIVE;
    }

    public Result evaluateAccount(SessionState session, StaffAccount account) {
        if (session == null || account == null) return Result.INVALID_STATE;
        if (session.staffId() != account.id() || session.role() != account.role())
            return Result.ACCOUNT_MISMATCH;
        if (!account.active()) return Result.ACCOUNT_DISABLED;
        if (session.authVersion() != account.authVersion()) return Result.AUTH_VERSION_CHANGED;
        if (session.mustChangePassword() != account.mustChangePassword()) return Result.ACCOUNT_MISMATCH;
        return Result.ACTIVE;
    }

    /** Caller must also verify the account before accepting activity. */
    public SessionState recordActivity(SessionState session, Instant now, boolean explicitActivity) {
        Result result = evaluate(session, now);
        if (result != Result.ACTIVE && result != Result.WARNING)
            throw new IllegalStateException(result.name());
        if (!explicitActivity) return session;
        return new SessionState(session.staffId(), session.role(), session.authVersion(),
                session.authenticatedAt(), now, session.mustChangePassword());
    }
}
