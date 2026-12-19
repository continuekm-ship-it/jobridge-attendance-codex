package jp.jobridge.attendance.config;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.State;

/** QR-IMPL19 (candidate, unwired, no I/O): builders for the externally established facts of {@link LocalIntegrationFacts}.
 * - {@link #generatedKey()}: a fresh 32-byte HMAC key from SecureRandom, held only in memory (never logged, stored or returned as text).
 *   A restart replaces it, so request ids issued before the restart become unverifiable (fail closed).
 * - {@link #monotonicTime(Clock)}: trusted time that never goes backwards; a rollback yields null (the dependent feature becomes unavailable).
 * - {@link #startupEvidence(State, BooleanSupplier...)} via {@link Checks}: every fact must be positively verified on each call; a failing or throwing check is false.
 * The real checks (database name, schema, exclusive host, unresolved work) belong to the separately approved entry and are passed in as suppliers. */
final class LocalIntegrationFactSources {
    private LocalIntegrationFactSources() {}
    private static final long LOCAL_KEY_ID = 1L;

    static Supplier<KeyMaterial> generatedKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        KeyMaterial key = new KeyMaterial(LOCAL_KEY_ID, bytes, true);
        java.util.Arrays.fill(bytes, (byte) 0);
        return () -> key;
    }

    static Supplier<Instant> monotonicTime(Clock clock) {
        if (clock == null) return null;
        var last = new java.util.concurrent.atomic.AtomicReference<Instant>(Instant.EPOCH);
        return () -> {
            Instant now = clock.instant();
            if (now == null) return null;
            while (true) {
                Instant seen = last.get();
                if (now.isBefore(seen)) return null;
                if (last.compareAndSet(seen, now)) return now;
            }
        };
    }

    /** Checks the entry must verify itself. Absent (null) check = not verified = false. */
    record Checks(BooleanSupplier verifiedExternalState, BooleanSupplier trustedClock, BooleanSupplier correctDatabase,
                  BooleanSupplier schemaVerified, BooleanSupplier currentKey, BooleanSupplier noUnresolvedWork,
                  BooleanSupplier exclusiveHost, BooleanSupplier cleanOrReconciled) {}

    private static boolean ok(BooleanSupplier check) {
        if (check == null) return false;
        try { return check.getAsBoolean(); } catch (RuntimeException failure) { return false; }
    }

    static Supplier<StartupEvidence> startupEvidence(State state, Checks checks) {
        if (state == null || checks == null) return null;
        return () -> new StartupEvidence(state, ok(checks.verifiedExternalState()), ok(checks.trustedClock()),
                ok(checks.correctDatabase()), ok(checks.schemaVerified()), ok(checks.currentKey()),
                ok(checks.noUnresolvedWork()), ok(checks.exclusiveHost()), ok(checks.cleanOrReconciled()));
    }

    /** Reconcile administrator evidence is never supplied by default: every reconcile is refused. */
    static Supplier<QrGuardTrust.AdminEvidence> noReconcileAdmin() { return () -> null; }
}
