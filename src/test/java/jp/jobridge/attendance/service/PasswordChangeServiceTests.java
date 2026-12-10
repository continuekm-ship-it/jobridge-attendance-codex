package jp.jobridge.attendance.service;

import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PasswordChangeServiceTests {
    private final Fixture data = new Fixture();
    private final MutableClock clock = new MutableClock();
    private final PasswordChangeService passwords = service(HASHES);

    @Test void c01ReplacesHashAndOldPasswordNoLongerMatches() {
        assertEquals(Status.SUCCESS, passwords.change(data.principal(), OLD, NEW, NEW));
        assertTrue(HASHES.matches(NEW, data.hash));
        assertFalse(HASHES.matches(OLD, data.hash));
    }

    @Test void c02WrongCurrentPasswordUsesSharedPersistentLock() {
        for (int i = 0; i < 5; i++) {
            assertEquals(Status.AUTH_FAILED, passwords.change(data.principal(), "wrong", NEW, NEW));
        }
        assertEquals(clock.instant().plusSeconds(300), data.attempts.lockedUntil());
        assertEquals(Status.AUTH_FAILED, passwords.change(data.principal(), OLD, NEW, NEW));
        assertEquals(5, data.logins);
        assertEquals(1, data.authVersion);
    }

    @Test void c03RejectsSameMismatchAndMalformedInputs() {
        assertEquals(Status.INVALID_INPUT, passwords.change(data.principal(), OLD, OLD, OLD));
        assertEquals(Status.INVALID_INPUT, passwords.change(data.principal(), OLD, NEW, OLD));
        assertEquals(Status.INVALID_INPUT, passwords.change(data.principal(), "\uD800", NEW, NEW));
        assertEquals(HASH, data.hash);
    }

    @Test void c04ClearsForcedChangeAndIncrementsAuthenticationVersion() {
        data.forced = true;
        assertEquals(Status.SUCCESS, passwords.change(data.principal(), OLD, NEW, NEW));
        assertFalse(data.forced);
        assertEquals(2, data.authVersion);
    }

    @Test void c05RejectsConcurrentChangesAndDeactivation() {
        var hashes = mock(PasswordHashService.class);
        when(hashes.isSupportedHash(HASH)).thenReturn(true);
        when(hashes.matches(OLD, HASH)).thenReturn(true);
        when(hashes.encode(NEW)).thenAnswer(invocation -> { data.authVersion++; return HASH; });
        assertEquals(Status.CONFLICT, service(hashes).change(data.principal(), OLD, NEW, NEW));
        doAnswer(invocation -> { data.active = false; return HASH; }).when(hashes).encode(NEW);
        assertEquals(Status.CONFLICT, service(hashes).change(data.principal(), OLD, NEW, NEW));
    }

    @Test void c06SeparatesRollbackUncertainCommitAndOtherSessions() {
        var sessions = new SessionService(data, clock);
        var principal = data.principal();
        var other = sessions.open(principal);
        data.transactionFailure = Outcome.ROLLED_BACK;
        assertEquals(Status.INTERNAL_ERROR, passwords.change(principal, OLD, NEW, NEW));
        assertNotNull(sessions.validate(other, principal, false));
        data.transactionFailure = Outcome.COMMIT_UNKNOWN;
        assertEquals(Status.COMMIT_UNKNOWN, passwords.change(principal, OLD, NEW, NEW));
        assertNotNull(sessions.validate(other, principal, false));
        var cannotVerify = sessions.open(principal);
        data.readFailure = true;
        assertNull(sessions.validate(cannotVerify, principal, false));
        data.readFailure = false;
        data.authVersion++;
        assertNull(sessions.validate(other, principal, false));
    }

    @Test void c06MismatchDistinguishesRollbackFromUnknownResultWithoutRetry() {
        var state = mock(AuthenticationStateRepository.class);
        var service = new PasswordChangeService(data, state, HASHES, new AuthenticationAdmissionControl(), clock);
        var principal = data.principal();
        var now = clock.instant();
        when(state.recordPasswordMismatch(principal.staffId(), principal.authVersion(), now))
                .thenReturn(Outcome.ROLLED_BACK, Outcome.COMMIT_UNKNOWN);

        assertEquals(Status.INTERNAL_ERROR, service.change(principal, "wrong", NEW, NEW));
        verify(state).recordPasswordMismatch(principal.staffId(), principal.authVersion(), now);
        verifyNoMoreInteractions(state);
        clearInvocations(state);

        assertEquals(Status.COMMIT_UNKNOWN, service.change(principal, "wrong", NEW, NEW));
        verify(state).recordPasswordMismatch(principal.staffId(), principal.authVersion(), now);
        verifyNoMoreInteractions(state);
    }

    @Test void c06MismatchWriteExceptionIsUnknownWithoutRetry() {
        var state = mock(AuthenticationStateRepository.class);
        var service = new PasswordChangeService(data, state, HASHES, new AuthenticationAdmissionControl(), clock);
        var principal = data.principal();
        var now = clock.instant();
        when(state.recordPasswordMismatch(principal.staffId(), principal.authVersion(), now))
                .thenThrow(new IllegalStateException("Simulated write failure"));

        assertEquals(Status.COMMIT_UNKNOWN, service.change(principal, "wrong", NEW, NEW));
        verify(state).recordPasswordMismatch(principal.staffId(), principal.authVersion(), now);
        verifyNoMoreInteractions(state);
    }

    @Test void c06PasswordWriteExceptionIsUnknownWithoutRetryButPreWriteFailuresAreInternalErrors() {
        var state = mock(AuthenticationStateRepository.class);
        var hashes = mock(PasswordHashService.class);
        var service = new PasswordChangeService(data, state, hashes, new AuthenticationAdmissionControl(), clock);
        var principal = data.principal();
        var now = clock.instant();
        when(hashes.isSupportedHash(HASH)).thenReturn(true);
        when(hashes.matches(OLD, HASH)).thenReturn(true);
        when(hashes.encode(NEW)).thenThrow(new IllegalStateException("Simulated encoding failure"))
                .thenReturn(HASH);
        when(state.changeOwnPassword(principal.staffId(), principal.authVersion(), HASH, now))
                .thenThrow(new IllegalStateException("Simulated write failure"));

        data.readFailure = true;
        assertEquals(Status.INTERNAL_ERROR, service.change(principal, OLD, NEW, NEW));
        data.readFailure = false;
        assertEquals(Status.INTERNAL_ERROR, service.change(principal, OLD, NEW, NEW));
        verifyNoInteractions(state);

        assertEquals(Status.COMMIT_UNKNOWN, service.change(principal, OLD, NEW, NEW));
        verify(state).changeOwnPassword(principal.staffId(), principal.authVersion(), HASH, now);
        verifyNoMoreInteractions(state);
    }

    private PasswordChangeService service(PasswordHashService hashes) {
        return new PasswordChangeService(data, data, hashes, new AuthenticationAdmissionControl(), clock);
    }
}
