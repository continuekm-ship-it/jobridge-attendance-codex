package jp.jobridge.attendance.service;

import java.time.Clock;
import java.time.Instant;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Reason;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.PasswordPolicy;
import jp.jobridge.attendance.security.StaffPrincipal;

public final class PasswordChangeService {
    private final StaffRepository staff;
    private final AuthenticationStateRepository state;
    private final PasswordHashService hashes;
    private final AuthenticationAdmissionControl admission;
    private final Clock clock;
    private final PasswordPolicy policy = new PasswordPolicy();

    public PasswordChangeService(StaffRepository staff, AuthenticationStateRepository state,
            PasswordHashService hashes, AuthenticationAdmissionControl admission, Clock clock) {
        this.staff = staff;
        this.state = state;
        this.hashes = hashes;
        this.admission = admission;
        this.clock = clock;
    }

    public Status change(StaffPrincipal principal, String current, String password, String confirmation) {
        return change(principal, current, password, confirmation, null);
    }

    public Status change(StaffPrincipal principal, String current, String password, String confirmation, String address) {
        if (principal == null) return Status.AUTH_FAILED;
        if (policy.validateLoginInput(current) != PasswordPolicy.Result.VALID
                || policy.validateConfirmation(password, confirmation) != PasswordPolicy.Result.VALID
                || current.equals(password)) return Status.INVALID_INPUT;
        if (staff == null || state == null) return Status.UNAVAILABLE;
        try (var permit = admission.acquire()) {
            StaffAccount account = staff.findById(principal.staffId()).orElse(null);
            if (account == null || !account.active() || account.id() != principal.staffId()
                    || account.authVersion() != principal.authVersion() || account.role() != principal.role()
                    || account.mustChangePassword() != principal.mustChangePassword())
                return denied(Reason.CONFLICT, principal.staffId(), address, Status.CONFLICT);
            if (AuthenticationService.locked(account, clock.instant()))
                return denied(Reason.LOCKED, account.id(), address, Status.AUTH_FAILED);
            if (!hashes.isSupportedHash(account.passwordHash()))
                return denied(Reason.INVALID_HASH, account.id(), address, Status.AUTH_FAILED);
            if (!hashes.matches(current, account.passwordHash())) {
                Instant now = clock.instant();
                Outcome outcome;
                try {
                    outcome = address == null ? state.recordPasswordMismatch(account.id(), account.authVersion(), now)
                            : state.recordPasswordMismatch(account.id(), account.authVersion(), now, address);
                } catch (RuntimeException uncertain) {
                    return Status.COMMIT_UNKNOWN;
                }
                return AuthenticationService.status(outcome, Status.AUTH_FAILED);
            }
            String hash = hashes.encode(password);
            Instant now = clock.instant();
            Outcome outcome;
            try {
                outcome = address == null ? state.changeOwnPassword(account.id(), account.authVersion(), hash, now)
                        : state.changeOwnPassword(account.id(), account.authVersion(), hash, now, address);
            } catch (RuntimeException uncertain) {
                return Status.COMMIT_UNKNOWN;
            }
            return AuthenticationService.status(outcome, Status.SUCCESS);
        } catch (AuthenticationAdmissionControl.Rejected rejected) {
            return AuthenticationService.admissionStatus(rejected);
        } catch (RuntimeException failure) {
            return Status.INTERNAL_ERROR;
        }
    }
    private Status denied(Reason reason, long id, String address, Status expected) {
        // Audit-only denial: never increment counters or claim success. An unclassified
        // write exception is still treated conservatively; no replay.
        Outcome outcome;
        try { outcome = state.recordPasswordDeniedAttempt(reason, id, clock.instant(), address); }
        catch (RuntimeException uncertain) { return Status.COMMIT_UNKNOWN; }
        if (outcome == Outcome.DENIED || outcome == Outcome.SUCCESS) return expected;
        return AuthenticationService.status(outcome, expected);
    }
}
