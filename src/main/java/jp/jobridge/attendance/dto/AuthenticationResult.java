package jp.jobridge.attendance.dto;

import jp.jobridge.attendance.security.StaffPrincipal;

public record AuthenticationResult(Status status, StaffPrincipal principal) {
    public enum Status {
        SUCCESS, AUTH_FAILED, INVALID_INPUT, CONFLICT, RATE_LIMIT, BUSY,
        UNAVAILABLE, INTERNAL_ERROR, COMMIT_UNKNOWN
    }

    public static AuthenticationResult of(Status status) {
        return new AuthenticationResult(status, null);
    }
}
