package jp.jobridge.attendance.service;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.model.LoginAttemptState;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class AuthenticationServiceTests {
    public static final String OLD = "synthetic current password";
    public static final String NEW = "synthetic replacement password";
    public static final PasswordHashService HASHES = new PasswordHashService();
    public static final String HASH = HASHES.encode(OLD);

    private final Fixture data = new Fixture();
    private final MutableClock clock = new MutableClock();
    private final AuthenticationService service = new AuthenticationService(data, data, HASHES,
            new AuthenticationAdmissionControl(), new UnknownLoginAttemptTracker(), clock);

    @Test void a01ReturnsCommittedPrincipal() {
        var result = service.authenticate("fictional", OLD);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(data.principal(), result.principal());
    }

    @Test void a02PersistsWrongPasswordCount() {
        assertEquals(Status.AUTH_FAILED, service.authenticate("fictional", "wrong").status());
        assertEquals(1, data.attempts.failedCount());
    }

    @Test void a03FifthFailureLocksWithoutExtending() {
        for (int i = 0; i < 5; i++) service.authenticate("fictional", "wrong");
        Instant until = clock.instant().plusSeconds(300);
        assertEquals(until, data.attempts.lockedUntil());
        clock.advance(60);
        assertEquals(Status.AUTH_FAILED, service.authenticate("fictional", OLD).status());
        assertEquals(until, data.attempts.lockedUntil());
    }

    @Test void a04SuccessAtBoundaryClearsFailures() {
        data.attempts = new LoginAttemptState(5, clock.instant().plusSeconds(300));
        clock.advance(300);
        assertEquals(Status.SUCCESS, service.authenticate("fictional", OLD).status());
        assertEquals(new LoginAttemptState(0, null), data.attempts);
    }

    @Test void a05UnifiesCredentialDenials() {
        assertEquals(Status.AUTH_FAILED, service.authenticate("unknown", OLD).status());
        assertNull(data.deniedSubject);
        assertEquals(Status.AUTH_FAILED, service.authenticate("fictional", "wrong").status());
        data.active = false;
        assertEquals(Status.AUTH_FAILED, service.authenticate("fictional", OLD).status());
        data.active = true;
        data.attempts = new LoginAttemptState(5, clock.instant().plusSeconds(300));
        assertEquals(Status.AUTH_FAILED, service.authenticate("fictional", OLD).status());
        data.attempts = new LoginAttemptState(0, null);
        data.hash = "invalid";
        assertEquals(Status.AUTH_FAILED, service.authenticate("fictional", OLD).status());
    }

    @Test void a06ConcurrentMismatchesUseLatestCounter() throws Exception {
        try (var executor = Executors.newFixedThreadPool(5)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Status>>();
            for (int i = 0; i < 5; i++) {
                futures.add(executor.submit(() -> service.authenticate("fictional", "wrong").status()));
            }
            for (var future : futures) assertEquals(Status.AUTH_FAILED, future.get(5, TimeUnit.SECONDS));
        }
        assertEquals(5, data.attempts.failedCount());
    }

    @Test void a07RejectsAccountChangesDuringVerification() {
        PasswordHashService hashes = mock(PasswordHashService.class);
        when(hashes.isSupportedHash(HASH)).thenReturn(true);
        when(hashes.matches(OLD, HASH)).thenAnswer(invocation -> {
            data.authVersion++;
            return true;
        });
        var auth = new AuthenticationService(data, data, hashes, new AuthenticationAdmissionControl(),
                new UnknownLoginAttemptTracker(), clock);
        assertEquals(Status.CONFLICT, auth.authenticate("fictional", OLD).status());
        when(hashes.matches(OLD, HASH)).thenAnswer(invocation -> {
            data.active = false;
            return true;
        });
        assertEquals(Status.CONFLICT, auth.authenticate("fictional", OLD).status());
    }

    @Test void a08RejectsRolledBackAuditWithoutCounterChange() {
        data.attempts = new LoginAttemptState(3, null);
        data.forced = true;
        data.auditFailure = true;
        var before = data.findById(1).orElseThrow();
        var result = assertDoesNotThrow(() -> service.authenticate("fictional", OLD));
        assertEquals(Status.INTERNAL_ERROR, result.status());
        assertNull(result.principal());
        assertEquals(1, data.logins);
        assertEquals(1, data.auditWrites);
        assertEquals(0, data.committedAuditWrites);
        assertEquals(new LoginAttemptState(0, null), data.stagedAttempts);
        var after = data.findById(1).orElseThrow();
        assertEquals(before.failedLoginCount(), after.failedLoginCount());
        assertEquals(before.lockedUntilEpochMs(), after.lockedUntilEpochMs());
        assertEquals(before.authVersion(), after.authVersion());
        assertEquals(before.version(), after.version());
        assertEquals(before.updatedAtEpochMs(), after.updatedAtEpochMs());
        assertEquals(before.mustChangePassword(), after.mustChangePassword());
        assertEquals(before.active(), after.active());
        assertEquals(before.role(), after.role());
        assertTrue(before.passwordHash().equals(after.passwordHash()));
        assertFalse(result.toString().contains(OLD));
        assertFalse(result.toString().contains(HASH));

        data.auditFailure = false;
        data.transactionFailure = AuthenticationStateRepository.Outcome.COMMIT_UNKNOWN;
        var uncertain = service.authenticate("fictional", OLD);
        assertEquals(Status.COMMIT_UNKNOWN, uncertain.status());
        assertNull(uncertain.principal());
        assertEquals(2, data.logins);
    }

    @Test void a09RejectsMissingRepositoryReadFailureAndUncertainCommit() {
        var missing = new AuthenticationService(data, null, HASHES, new AuthenticationAdmissionControl(),
                new UnknownLoginAttemptTracker(), clock);
        assertEquals(Status.UNAVAILABLE, missing.authenticate("fictional", OLD).status());
        data.readFailure = true;
        assertEquals(Status.INTERNAL_ERROR, service.authenticate("fictional", OLD).status());
        data.readFailure = false;
        data.transactionFailure = AuthenticationStateRepository.Outcome.COMMIT_UNKNOWN;
        assertEquals(Status.COMMIT_UNKNOWN, service.authenticate("fictional", OLD).status());
        assertEquals(1, data.logins);
    }

    public static final class MutableClock extends Clock {
        private volatile Instant time = Instant.parse("2026-12-08T00:00:00Z");
        @Override public Instant instant() { return time; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
        public void advance(long seconds) { time = time.plusSeconds(seconds); }
    }

    public static class Fixture implements StaffRepository, AuthenticationStateRepository {
        private final LoginAttemptPolicy policy = new LoginAttemptPolicy();
        public volatile StaffRole role = StaffRole.STAFF;
        public volatile boolean active = true;
        public volatile boolean forced;
        public volatile boolean readFailure;
        public volatile long authVersion = 1;
        public volatile LoginAttemptState attempts = new LoginAttemptState(0, null);
        public volatile String hash = HASH;
        public volatile Outcome transactionFailure;
        public Long deniedSubject;
        public int logins;
        boolean auditFailure;
        int auditWrites;
        int committedAuditWrites;
        LoginAttemptState stagedAttempts;

        public StaffPrincipal principal() { return new StaffPrincipal(1, role, authVersion, forced); }

        @Override public synchronized Optional<StaffAccount> findById(long id) {
            if (readFailure) throw new IllegalStateException("READ_FAILED");
            if (id != 1) return Optional.empty();
            return Optional.of(new StaffAccount(1, "fictional", "架空職員", hash, role, active,
                    forced, attempts.failedCount(),
                    attempts.lockedUntil() == null ? null : attempts.lockedUntil().toEpochMilli(),
                    authVersion, authVersion, 0, 0));
        }

        @Override public Optional<StaffAccount> findByLoginId(String login) {
            return "fictional".equals(login) ? findById(1) : Optional.empty();
        }

        @Override public List<StaffSummary> findAllSummaries() { return List.of(); }

        @Override public synchronized LoginCompletion completeLogin(long id, long expected,
                boolean matched, Instant now) {
            logins++;
            Outcome refusal = refusal(id, expected, now);
            if (refusal != null) return new LoginCompletion(refusal, null);
            stagedAttempts = matched ? policy.onSuccess(attempts, now) : policy.onFailure(attempts, now);
            try {
                writeLoginAudit();
            } catch (IllegalStateException simulatedAuditFailure) {
                return new LoginCompletion(Outcome.ROLLED_BACK, null);
            }
            attempts = stagedAttempts;
            committedAuditWrites++;
            return new LoginCompletion(matched ? Outcome.SUCCESS : Outcome.DENIED, matched ? principal() : null);
        }

        private void writeLoginAudit() {
            auditWrites++;
            if (auditFailure) throw new IllegalStateException(OLD + HASH);
        }

        @Override public synchronized Outcome recordPasswordMismatch(long id, long expected, Instant now) {
            return completeLogin(id, expected, false, now).outcome();
        }

        @Override public synchronized Outcome changeOwnPassword(long id, long expected,
                String newHash, Instant now) {
            Outcome refusal = refusal(id, expected, now);
            if (refusal != null) return refusal;
            hash = newHash;
            authVersion++;
            forced = false;
            attempts = policy.onSuccess(attempts, now);
            return Outcome.SUCCESS;
        }

        @Override public synchronized Outcome recordDeniedAttempt(Reason reason, Long id, Instant now) {
            deniedSubject = id;
            return transactionFailure == null ? Outcome.SUCCESS : transactionFailure;
        }

        private Outcome refusal(long id, long expected, Instant now) {
            if (id != 1 || !active || expected != authVersion) return Outcome.CONFLICT;
            if (policy.isLocked(attempts, now)) return Outcome.DENIED;
            return transactionFailure;
        }
    }
}
