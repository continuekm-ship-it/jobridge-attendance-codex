package jp.jobridge.attendance.security;

import java.time.Duration;
import java.time.Instant;
import jp.jobridge.attendance.model.LoginAttemptState;

public final class LoginAttemptPolicy {
    public static final int MAX_FAILURES = 5;
    public static final Duration LOCK_DURATION = Duration.ofMinutes(5);

    private void requireState(LoginAttemptState state, Instant now) {
        if (state == null || now == null) throw new IllegalArgumentException("INVALID_LOGIN_ATTEMPT_STATE");
    }

    public boolean isLocked(LoginAttemptState state, Instant now) {
        requireState(state, now);
        return state.lockedUntil() != null && now.isBefore(state.lockedUntil());
    }

    public LoginAttemptState onFailure(LoginAttemptState state, Instant now) {
        requireState(state, now);
        if (isLocked(state, now)) return state;
        int next = state.lockedUntil() == null ? state.failedCount() + 1 : 1;
        return new LoginAttemptState(next, next == MAX_FAILURES ? now.plus(LOCK_DURATION) : null);
    }

    public LoginAttemptState onSuccess(LoginAttemptState state, Instant now) {
        requireState(state, now);
        return isLocked(state, now) ? state : new LoginAttemptState(0, null);
    }
}
