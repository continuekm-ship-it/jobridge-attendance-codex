package jp.jobridge.attendance.config;

import java.util.function.Supplier;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;

/** QR-IMPL16: server-side {@link QrGuardTrust}. Package-private, unwired (not a bean).
 * - verifiedPostCsrf(): only the thread-local fact set by {@link QrRequestCsrfFact.Filter} after Spring's CsrfFilter; outside a verified POST it is false.
 * - key / safety / reconcile administrator: supplied by the caller's independent sources (never from request data). An absent supplier, a null
 *   value or any exception yields null, which the guard repository treats as "deny" (it refuses to build a context without key and safety).
 * Nothing is cached, so a revoked key, a changed safety state or a finished session takes effect on the next call. */
final class QrServerGuardTrust implements QrGuardTrust {
    private final Supplier<KeyMaterial> key;
    private final Supplier<StartupEvidence> safety;
    private final Supplier<AdminEvidence> admin;

    QrServerGuardTrust(Supplier<KeyMaterial> key, Supplier<StartupEvidence> safety, Supplier<AdminEvidence> admin) {
        this.key = key; this.safety = safety; this.admin = admin;
    }
    private static <T> T get(Supplier<T> s) {
        if (s == null) return null;
        try { return s.get(); } catch (RuntimeException failure) { return null; }
    }
    @Override public KeyMaterial key() { return get(key); }
    @Override public StartupEvidence safety() { return get(safety); }
    @Override public boolean verifiedPostCsrf() { return QrRequestCsrfFact.verified(); }
    @Override public AdminEvidence reconcileAdmin() { return get(admin); }
    @Override public String toString() { return "QrServerGuardTrust[REDACTED]"; }
}
