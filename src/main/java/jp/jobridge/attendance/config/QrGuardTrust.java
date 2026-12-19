package jp.jobridge.attendance.config;

import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;

/** Externally trusted facts the guard adapter cannot derive from the guard row (stage 3 wiring).
 * Implementations must come from the server, never from request parameters. Missing facts must deny. */
interface QrGuardTrust {
    KeyMaterial key();
    StartupEvidence safety();
    /** True only when the current authenticated HTTP POST passed CSRF verification outside caller control. */
    boolean verifiedPostCsrf();
    /** Facts about the administrator performing a reconcile, from the authenticated server session only.
     * Default null = no administrator evidence, so every reconcile is refused. */
    record AdminEvidence(long staffId, long authVersion, boolean workerDrainedAndFenced, String reasonCode) {
        public AdminEvidence {
            if (staffId <= 0 || authVersion <= 0 || !QrAdminSql.validReasonCode(reasonCode)) throw new IllegalArgumentException("INVALID_ADMIN_EVIDENCE");
        }
        @Override public String toString() { return "QrAdminEvidence[REDACTED]"; }
    }
    default AdminEvidence reconcileAdmin() { return null; }
}
