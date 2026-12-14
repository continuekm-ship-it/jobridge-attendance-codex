package jp.jobridge.attendance.repository;

import java.time.Instant;
import jp.jobridge.attendance.dto.StaffManagementResult.Listing;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.StaffPrincipal;

/** No Spring registration or connection activation implied. All updates must reauthorize inside TX. */
public interface StaffManagementRepository {
    enum Action { CREATE, RENAME, CHANGE_ROLE, DEACTIVATE, REACTIVATE, RESET_PASSWORD }
    // Contains a hash, never plaintext. Redact diagnostics, and never return this object to Web.
    record Command(Action action, long targetId, long expectedVersion, String loginId,
                   String name, StaffRole role, String passwordHash) {
        @Override public String toString() { return "StaffManagementCommand[REDACTED]"; }
    }
    // Internal preflight only: compare the proposed plaintext with the old hash outside TX.
    // Final write still checks the same target version under the full management lock.
    record ReactivationPreparation(Status status, String previousHash) {
        public ReactivationPreparation {
            if (status == null || (status == Status.SUCCESS) != (previousHash != null))
                throw new IllegalArgumentException("INVALID_REACTIVATION_PREPARATION");
        }
        @Override public String toString() { return "ReactivationPreparation[REDACTED]"; }
    }
    ReactivationPreparation prepareReactivation(StaffPrincipal actor, long targetId, long expectedVersion, Instant requested);
    Listing list(StaffPrincipal actor, Instant requested);
    Status change(StaffPrincipal actor, Command command, Instant requested, String address);
}
