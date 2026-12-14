package jp.jobridge.attendance.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import jp.jobridge.attendance.controller.AuthController;
import jp.jobridge.attendance.dto.AuthenticationResult;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.service.AuthenticationService;
import jp.jobridge.attendance.service.PasswordChangeService;
import jp.jobridge.attendance.service.SessionService;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** DB-free audit contract additions. Existing real SecurityFilterChain tests remain required. */
class AuthenticationAuditTests {
    private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
    private static final String OLD = "synthetic-old-password", NEXT = "synthetic-new-password";

    @Test void sharedAdmissionAggregatesBothEntryPointsWithoutAccountReads() {
        var tick = new AtomicLong();
        var state = mock(AuthenticationStateRepository.class);
        var staff = mock(StaffRepository.class);
        var hashes = mock(PasswordHashService.class);
        var admission = new AuthenticationAdmissionControl(tick::get, new Semaphore(0) {
            @Override public boolean tryAcquire(long timeout, TimeUnit unit) { return false; }
        }, CLOCK, event -> {
            if (state.recordAdmissionAudit(event.time(), event.rateLimit(), event.busy()) != Outcome.SUCCESS)
                throw new IllegalStateException("AUTH_ADMISSION_AUDIT_NOT_CONFIRMED");
        });
        var login = new AuthenticationService(staff, state, hashes, admission, new UnknownLoginAttemptTracker(), CLOCK);
        var password = new PasswordChangeService(staff, state, hashes, admission, CLOCK);
        var principal = new StaffPrincipal(7, StaffRole.ADMIN, 1, false);
        when(state.recordAdmissionAudit(Instant.EPOCH, 0, 1)).thenReturn(Outcome.COMMIT_UNKNOWN);
        assertEquals(Status.BUSY, login.authenticate("fictional", OLD).status());
        assertEquals(Status.BUSY, password.change(principal, OLD, NEXT, NEXT));
        for (int i = 0; i < 22; i++) assertEquals(Status.BUSY, login.authenticate("fictional", OLD).status());
        assertEquals(Status.RATE_LIMIT, password.change(principal, OLD, NEXT, NEXT));
        verify(state).recordAdmissionAudit(Instant.EPOCH, 0, 1);
        verifyNoMoreInteractions(state);
        tick.set(TimeUnit.SECONDS.toNanos(60));
        when(state.recordAdmissionAudit(Instant.EPOCH, 1, 24)).thenReturn(Outcome.SUCCESS);
        assertEquals(Status.BUSY, password.change(principal, OLD, NEXT, NEXT));
        verify(state).recordAdmissionAudit(Instant.EPOCH, 1, 24);
        verifyNoMoreInteractions(state); verifyNoInteractions(staff, hashes);
    }

    @Test void providerForwardsAddressAndErasesCredentialsOnFailure() {
        var service = mock(AuthenticationService.class);
        when(service.authenticate("fictional", OLD, "192.0.2.8")).thenReturn(AuthenticationResult.of(Status.AUTH_FAILED));
        var token = UsernamePasswordAuthenticationToken.unauthenticated("fictional", OLD);
        assertThrows(StaffAuthenticationProvider.Failed.class,
                () -> new StaffAuthenticationProvider(service).authenticate(token, "192.0.2.8"));
        assertNull(token.getCredentials());
        verify(service).authenticate("fictional", OLD, "192.0.2.8");
    }

    @Test void controllerUsesRemoteAddressNotForwardingHeaders() throws Exception {
        var service = mock(AuthenticationService.class);
        var passwords = mock(PasswordChangeService.class);
        var principal = new StaffPrincipal(7, StaffRole.ADMIN, 1, false);
        when(service.authenticate("fictional", OLD, "192.0.2.8")).thenReturn(AuthenticationResult.of(Status.AUTH_FAILED));
        when(passwords.change(principal, OLD, NEXT, NEXT, "192.0.2.8")).thenReturn(Status.AUTH_FAILED);
        var controller = new AuthController(new StaffAuthenticationProvider(service), passwords,
                mock(SessionService.class), new HttpSessionSecurityContextRepository(), new HttpSessionCsrfTokenRepository());
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        // This checks only the controller's transport of the address, not Web authorization.
        mvc.perform(post("/login").param("loginId", "fictional").param("password", OLD)
                .header("X-Forwarded-For", "198.51.100.9").with(req -> { req.setRemoteAddr("192.0.2.8"); return req; }))
                .andExpect(status().isUnauthorized());
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, java.util.List.of()));
        SecurityContextHolder.setContext(context);
        try {
            mvc.perform(post("/password").param("currentPassword", OLD).param("newPassword", NEXT).param("confirmation", NEXT)
                    .header("Forwarded", "for=198.51.100.9").with(req -> { req.setRemoteAddr("192.0.2.8"); return req; }))
                    .andExpect(status().isUnauthorized());
        } finally { SecurityContextHolder.clearContext(); }
        verify(service).authenticate("fictional", OLD, "192.0.2.8");
        verify(passwords).change(principal, OLD, NEXT, NEXT, "192.0.2.8");
    }
}
