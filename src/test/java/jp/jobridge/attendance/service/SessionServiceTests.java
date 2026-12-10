package jp.jobridge.attendance.service;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionServiceTests {
    private final Fixture data = new Fixture();
    private final MutableClock clock = new MutableClock();
    private final SessionService sessions = new SessionService(data, clock);
    private final StaffPrincipal principal = data.principal();

    @Test void s01RequiresTimeAndAccountChecks() {
        var handle = sessions.open(principal);
        assertNotNull(sessions.validate(handle, principal, false));
        data.forced = true;
        assertNull(sessions.validate(handle, principal, false));
    }

    @Test void s02WarnsAtNineAndExpiresAtTenMinutes() {
        var handle = sessions.open(principal);
        clock.advance(539);
        assertFalse(sessions.validate(handle, principal, false).warning());
        clock.advance(1);
        assertTrue(sessions.validate(handle, principal, false).warning());
        clock.advance(60);
        assertNull(sessions.validate(handle, principal, false));
    }

    @Test void s03ExpiresAtTwelveHoursDespiteActivity() {
        var handle = sessions.open(principal);
        for (int i = 0; i < 86; i++) {
            clock.advance(500);
            assertNotNull(sessions.validate(handle, principal, true));
        }
        clock.advance(200);
        assertNull(sessions.validate(handle, principal, true));
    }

    @Test void s04ExtendsOnlyExplicitActivity() {
        var continued = sessions.open(principal);
        var polled = sessions.open(principal);
        clock.advance(540);
        assertTrue(sessions.validate(polled, principal, false).warning());
        assertFalse(sessions.validate(continued, principal, true).warning());
        clock.advance(60);
        assertNull(sessions.validate(polled, principal, false));
        assertNotNull(sessions.validate(continued, principal, false));
    }

    @Test void s05RejectsInactiveRoleOrVersionChange() {
        data.active = false;
        assertNull(sessions.validate(sessions.open(principal), principal, false));
        data.active = true;
        data.role = StaffRole.ADMIN;
        assertNull(sessions.validate(sessions.open(principal), principal, false));
        data.role = StaffRole.STAFF;
        data.authVersion++;
        assertNull(sessions.validate(sessions.open(principal), principal, false));
    }

    @Test void s06LogoutAffectsOnlyOneHandle() {
        var first = sessions.open(principal);
        var other = sessions.open(principal);
        sessions.invalidate(first);
        assertNull(sessions.validate(first, principal, false));
        assertNotNull(sessions.validate(other, principal, false));
    }

    @Test void s07ConcurrentInvalidationAndClockReversalCannotReviveSession() throws Exception {
        var readStarted = new CountDownLatch(1);
        var releaseRead = new CountDownLatch(1);
        var delayed = new Fixture() {
            @Override public java.util.Optional<jp.jobridge.attendance.model.StaffAccount> findById(long id) {
                readStarted.countDown();
                try {
                    if (!releaseRead.await(3, TimeUnit.SECONDS)) throw new IllegalStateException();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException();
                }
                return super.findById(id);
            }
        };
        var service = new SessionService(delayed, clock);
        var handle = service.open(principal);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var pending = executor.submit(() -> service.validate(handle, principal, true));
            try {
                assertTrue(readStarted.await(2, TimeUnit.SECONDS));
                service.invalidate(handle);
            } finally {
                releaseRead.countDown();
            }
            assertNull(pending.get(3, TimeUnit.SECONDS));
        }
        var reversed = sessions.open(principal);
        clock.advance(-1);
        assertNull(sessions.validate(reversed, principal, false));
        clock.advance(1);
        assertNull(sessions.validate(reversed, principal, true));
    }

    @Test void s08RejectsUnavailableAccountAndInvalidPrincipal() {
        data.readFailure = true;
        assertNull(sessions.validate(sessions.open(principal), principal, false));
        assertNull(sessions.validate(sessions.open(principal), null, false));
        assertNull(sessions.validate(null, principal, false));
    }
}
