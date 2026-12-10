package jp.jobridge.attendance.repository;

import java.time.Instant;
import jp.jobridge.attendance.security.StaffPrincipal;

/**
 * Transaction boundary for IMP-02C. Recheck active, authVersion and lock against the
 * current locked row. Use its current counters and write the audit event in the
 * same transaction, including denied business outcomes. Return success only
 * after a confirmed commit. Return ROLLED_BACK when rollback is confirmed and
 * COMMIT_UNKNOWN when the write result cannot be established. Callers may
 * conservatively treat an unclassified exception from a write operation as
 * COMMIT_UNKNOWN. Never automatically retry a conflicting or uncertain operation.
 * Never expose secrets in exceptions or exception output.
 */
public interface AuthenticationStateRepository {
    enum Outcome { SUCCESS, DENIED, CONFLICT, ROLLED_BACK, COMMIT_UNKNOWN }
    enum Reason { UNKNOWN_LOGIN, INACTIVE, LOCKED, INVALID_HASH }
    record LoginCompletion(Outcome outcome, StaffPrincipal principal) {}

    /** On success reset failures; on mismatch increment with LoginAttemptPolicy. */
    LoginCompletion completeLogin(long staffId, long expectedAuthVersion,
            boolean matched, Instant now);

    /** Count a wrong current password using the same current-row lock policy. */
    Outcome recordPasswordMismatch(long staffId, long expectedAuthVersion, Instant now);

    /** Replace hash, clear forced change and lock, increment version and authVersion. */
    Outcome changeOwnPassword(long staffId, long expectedAuthVersion, String newHash, Instant now);

    /** Null staffId identifies an unknown subject. Reason is a fixed audit code. */
    Outcome recordDeniedAttempt(Reason reason, Long staffId, Instant now);
}
