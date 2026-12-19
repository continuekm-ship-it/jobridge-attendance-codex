package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicBoolean;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.State;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockFilterChain;

/** DB-free: the server trust takes facts only from its suppliers and the CSRF filter fact, and fails closed (null / false) otherwise. */
class QrServerGuardTrustTests {
    private static final StartupEvidence SAFE = new StartupEvidence(State.NORMAL, true, true, true, true, true, true, true, true);

    @Test void absentSuppliersAndFailuresDenyByNull() {
        var none = new QrServerGuardTrust(null, null, null);
        assertNull(none.key()); assertNull(none.safety()); assertNull(none.reconcileAdmin());
        var broken = new QrServerGuardTrust(() -> { throw new IllegalStateException("x"); }, () -> { throw new IllegalStateException("y"); }, () -> { throw new IllegalStateException("z"); });
        assertNull(broken.key()); assertNull(broken.safety()); assertNull(broken.reconcileAdmin());
    }
    @Test void suppliedFactsAreReturnedUncachedEachCall() {
        var key = new KeyMaterial(1, new byte[32], true);
        var current = new java.util.concurrent.atomic.AtomicReference<StartupEvidence>(SAFE);
        var admin = new QrGuardTrust.AdminEvidence(1, 4, true, "INITIAL_ACTIVATION");
        var trust = new QrServerGuardTrust(() -> key, current::get, () -> admin);
        assertSame(key, trust.key()); assertSame(SAFE, trust.safety()); assertSame(admin, trust.reconcileAdmin());
        current.set(null);
        assertNull(trust.safety());
    }
    @Test void csrfFactIsFalseOutsideAndOnlyTrueInsideAVerifiedPost() throws Exception {
        var trust = new QrServerGuardTrust(null, null, null);
        assertFalse(trust.verifiedPostCsrf());
        var seen = new AtomicBoolean();
        var post = new MockHttpServletRequest("POST", "/punch/reserve");
        new QrRequestCsrfFact.Filter().doFilter(post, new MockHttpServletResponse(), new MockFilterChain() {
            @Override public void doFilter(jakarta.servlet.ServletRequest rq, jakarta.servlet.ServletResponse rs) { seen.set(trust.verifiedPostCsrf()); }
        });
        assertTrue(seen.get());
        assertFalse(trust.verifiedPostCsrf());                       // cleared after the request
        seen.set(true);
        new QrRequestCsrfFact.Filter().doFilter(new MockHttpServletRequest("GET", "/punch"), new MockHttpServletResponse(), new MockFilterChain() {
            @Override public void doFilter(jakarta.servlet.ServletRequest rq, jakarta.servlet.ServletResponse rs) { seen.set(trust.verifiedPostCsrf()); }
        });
        assertFalse(seen.get());                                      // a GET never carries the fact
        var other = new Thread(() -> seen.set(trust.verifiedPostCsrf()));
        seen.set(true); other.start(); other.join();
        assertFalse(seen.get());
    }
    @Test void toStringRevealsNothing() {
        assertEquals("QrServerGuardTrust[REDACTED]", new QrServerGuardTrust(() -> new KeyMaterial(1, new byte[32], true), null, null).toString());
    }
}
