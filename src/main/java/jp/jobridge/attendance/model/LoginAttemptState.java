package jp.jobridge.attendance.model;

import java.time.Instant;

public record LoginAttemptState(int failedCount, Instant lockedUntil) {
    public LoginAttemptState {
        if (failedCount < 0 || failedCount > 5
                || ((failedCount == 5) != (lockedUntil != null))) {
            throw new IllegalArgumentException("INVALID_LOGIN_ATTEMPT_STATE");
        }
    }
}
