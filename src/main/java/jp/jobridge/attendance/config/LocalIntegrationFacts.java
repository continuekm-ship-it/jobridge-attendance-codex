package jp.jobridge.attendance.config;

import java.time.Instant;
import java.util.function.Supplier;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;

/** QR-IMPL18 (candidate, unwired): the externally established facts the local-integration wiring needs but can never derive from the database or a request:
 * the QR request-id HMAC key, the startup/safety evidence, the reconcile administrator evidence and a trusted time.
 * A separately approved entry provides this bean from its own sources (for example a key generated at start-up and held only in memory).
 * There is no default: without this bean the wiring cannot start. Any supplier may be null (= that fact is absent, so the dependent feature denies). */
record LocalIntegrationFacts(Supplier<KeyMaterial> key, Supplier<StartupEvidence> safety,
                             Supplier<QrGuardTrust.AdminEvidence> reconcileAdmin, Supplier<Instant> trustedTime) {
    @Override public String toString() { return "LocalIntegrationFacts[REDACTED]"; }
}
