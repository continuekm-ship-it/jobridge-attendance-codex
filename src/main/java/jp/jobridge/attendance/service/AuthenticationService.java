package jp.jobridge.attendance.service;

import java.time.Clock;
import java.time.Instant;
import jp.jobridge.attendance.dto.AuthenticationResult;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.model.LoginAttemptState;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Reason;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.LoginAttemptPolicy;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.PasswordPolicy;
import jp.jobridge.attendance.security.UnknownLoginAttemptTracker;

public final class AuthenticationService {
    private static final String DUMMY_HASH = "$argon2id$v=19$m=19456,t=2,p=1$"
            + "AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private final StaffRepository staff;
    private final AuthenticationStateRepository state;
    private final PasswordHashService hashes;
    private final AuthenticationAdmissionControl admission;
    private final UnknownLoginAttemptTracker unknown;
    private final Clock clock;
    private final PasswordPolicy passwords = new PasswordPolicy();
    private final StaffInputPolicy input = new StaffInputPolicy();

    public AuthenticationService(StaffRepository staff, AuthenticationStateRepository state,
            PasswordHashService hashes, AuthenticationAdmissionControl admission,
            UnknownLoginAttemptTracker unknown, Clock clock) {
        this.staff = staff;
        this.state = state;
        this.hashes = hashes;
        this.admission = admission;
        this.unknown = unknown;
        this.clock = clock;
    }

    public AuthenticationResult authenticate(String login, String password) {
        if (input.validateLoginId(login) != StaffInputPolicy.Result.VALID
                || passwords.validateLoginInput(password) != PasswordPolicy.Result.VALID) {
            return AuthenticationResult.of(Status.INVALID_INPUT);
        }
        if (staff == null || state == null) return AuthenticationResult.of(Status.UNAVAILABLE);
        try (var permit = admission.acquire()) {
            StaffAccount account = staff.findByLoginId(login).orElse(null);
            Instant now = clock.instant();
            Reason reason = denial(account, now);
            if (reason != null) {
                hashes.matches(password, DUMMY_HASH);
                if (account == null) unknown.recordFailure(login, now);
                return AuthenticationResult.of(status(state.recordDeniedAttempt(reason,
                        account == null ? null : account.id(), now), Status.AUTH_FAILED));
            }
            boolean matched = hashes.matches(password, account.passwordHash());
            var completion = state.completeLogin(account.id(), account.authVersion(), matched, clock.instant());
            if (matched && completion.outcome() == Outcome.SUCCESS && completion.principal() != null
                    && completion.principal().staffId() == account.id()
                    && completion.principal().authVersion() == account.authVersion()
                    && completion.principal().role() == account.role()
                    && completion.principal().mustChangePassword() == account.mustChangePassword()) {
                return new AuthenticationResult(Status.SUCCESS, completion.principal());
            }
            return AuthenticationResult.of(status(completion.outcome(), Status.AUTH_FAILED));
        } catch (AuthenticationAdmissionControl.Rejected rejected) {
            return AuthenticationResult.of(admissionStatus(rejected));
        } catch (RuntimeException failure) {
            return AuthenticationResult.of(Status.INTERNAL_ERROR);
        }
    }

    private Reason denial(StaffAccount account, Instant now) {
        if (account == null) return Reason.UNKNOWN_LOGIN;
        if (!account.active()) return Reason.INACTIVE;
        if (locked(account, now)) return Reason.LOCKED;
        return hashes.isSupportedHash(account.passwordHash()) ? null : Reason.INVALID_HASH;
    }

    static boolean locked(StaffAccount account, Instant now) {
        Long until = account.lockedUntilEpochMs();
        return new LoginAttemptPolicy().isLocked(new LoginAttemptState(account.failedLoginCount(),
                until == null ? null : Instant.ofEpochMilli(until)), now);
    }

    static Status admissionStatus(AuthenticationAdmissionControl.Rejected rejected) {
        return rejected.reason() == AuthenticationAdmissionControl.Rejection.RATE_LIMIT
                ? Status.RATE_LIMIT : Status.BUSY;
    }

    static Status status(Outcome outcome, Status success) {
        return switch (outcome) {
            case SUCCESS -> success;
            case DENIED -> Status.AUTH_FAILED;
            case CONFLICT -> Status.CONFLICT;
            case ROLLED_BACK -> Status.INTERNAL_ERROR;
            case COMMIT_UNKNOWN -> Status.COMMIT_UNKNOWN;
        };
    }
}
