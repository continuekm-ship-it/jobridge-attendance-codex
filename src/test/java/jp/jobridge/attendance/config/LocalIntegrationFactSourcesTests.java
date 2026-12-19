package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.State;
import org.junit.jupiter.api.Test;

/** DB-free, no I/O: the fact builders fail closed and never expose key material. */
class LocalIntegrationFactSourcesTests {
    private static final BooleanSupplier T = () -> true;
    private static LocalIntegrationFactSources.Checks all(BooleanSupplier c) { return new LocalIntegrationFactSources.Checks(c, c, c, c, c, c, c, c); }

    @Test void keyIsGeneratedOnceInMemoryAndRedacted() {
        var a = LocalIntegrationFactSources.generatedKey(); var b = LocalIntegrationFactSources.generatedKey();
        assertSame(a.get(), a.get()); assertNotSame(a.get(), b.get());
        assertEquals("QrKeyMaterial[REDACTED]", a.get().toString());
    }
    @Test void timeNeverGoesBackwards() {
        var now = new AtomicReference<>(Instant.parse("2026-12-19T00:00:00Z"));
        Clock clock = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId z) { return this; }
            @Override public Instant instant() { return now.get(); }
        };
        var time = LocalIntegrationFactSources.monotonicTime(clock);
        var first = time.get(); assertNotNull(first);
        now.set(first.plusSeconds(5)); assertEquals(first.plusSeconds(5), time.get());
        now.set(first); assertNull(time.get());
        now.set(first.plus(Duration.ofSeconds(9))); assertNotNull(time.get());
        assertNull(LocalIntegrationFactSources.monotonicTime(null));
    }
    @Test void evidenceNeedsEveryCheckAndFailsClosed() {
        var ok = LocalIntegrationFactSources.startupEvidence(State.NORMAL, all(T)).get();
        assertTrue(RecoverySafetyPolicy.normalOperationCandidate(ok));
        var broken = LocalIntegrationFactSources.startupEvidence(State.NORMAL, all(() -> { throw new IllegalStateException("x"); })).get();
        assertFalse(RecoverySafetyPolicy.normalOperationCandidate(broken));
        var missing = LocalIntegrationFactSources.startupEvidence(State.NORMAL,
                new LocalIntegrationFactSources.Checks(T, T, T, T, T, T, null, T)).get();
        assertFalse(missing.exclusiveHost()); assertFalse(RecoverySafetyPolicy.normalOperationCandidate(missing));
        assertFalse(RecoverySafetyPolicy.normalOperationCandidate(LocalIntegrationFactSources.startupEvidence(State.MAINTENANCE, all(T)).get()));
        assertNull(LocalIntegrationFactSources.startupEvidence(null, all(T)));
        assertNull(LocalIntegrationFactSources.startupEvidence(State.NORMAL, null));
    }
    @Test void checksAreReevaluatedEachCallAndAdminIsAbsent() {
        var flag = new java.util.concurrent.atomic.AtomicBoolean(true);
        var s = LocalIntegrationFactSources.startupEvidence(State.NORMAL, all(flag::get));
        assertTrue(RecoverySafetyPolicy.normalOperationCandidate(s.get()));
        flag.set(false); assertFalse(RecoverySafetyPolicy.normalOperationCandidate(s.get()));
        assertNull(LocalIntegrationFactSources.noReconcileAdmin().get());
    }
    @Test void classIsNotRegisteredWithSpring() {
        for (var a : LocalIntegrationFactSources.class.getAnnotations())
            assertFalse(a.annotationType().getName().startsWith("org.springframework"));
    }
}
