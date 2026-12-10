package jp.jobridge.attendance.model;

import java.time.Instant;

public record SessionState(long staffId, StaffRole role, long authVersion,
        Instant authenticatedAt, Instant lastActivityAt, boolean mustChangePassword) {
    public SessionState {
        if (staffId < 1 || authVersion < 1 || role == null || authenticatedAt == null
                || lastActivityAt == null || lastActivityAt.isBefore(authenticatedAt)) {
            throw new IllegalArgumentException("INVALID_SESSION_STATE");
        }
    }
}
