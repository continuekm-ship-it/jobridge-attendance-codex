package jp.jobridge.attendance.service;

import java.time.Clock;
import jp.jobridge.attendance.dto.StaffManagementResult.Listing;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository.Action;
import jp.jobridge.attendance.repository.StaffManagementRepository.Command;
import jp.jobridge.attendance.security.*;

public final class StaffManagementService {
    private final StaffManagementRepository repository;
    private final PasswordHashService hashes;
    private final AuthenticationAdmissionControl admission;
    private final Clock clock;
    private final StaffInputPolicy input = new StaffInputPolicy();
    private final PasswordPolicy passwords = new PasswordPolicy();
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    public StaffManagementService(StaffManagementRepository repository, PasswordHashService hashes,
                                  AuthenticationAdmissionControl admission, Clock clock) {
        this.repository = repository; this.hashes = hashes; this.admission = admission; this.clock = clock;
    }
    public boolean available() { return repository != null; }
    private boolean allowed(StaffPrincipal actor, Permission permission) {
        return actor != null && actor.staffId() > 0 && actor.authVersion() > 0 &&
            authorization.isAllowed(ActorType.STAFF, actor.role(), actor.mustChangePassword(), permission);
    }
    public Listing list(StaffPrincipal actor) {
        if (!allowed(actor, Permission.LIST_STAFF)) return Listing.failure(Status.DENIED);
        if (!available()) return Listing.failure(Status.UNAVAILABLE);
        try { return java.util.Objects.requireNonNull(repository.list(actor, clock.instant())); }
        catch (RuntimeException failure) { return Listing.failure(Status.INTERNAL_ERROR); }
    }
    public Status create(StaffPrincipal actor, String login, String name, StaffRole role,
                         String password, String confirmation, String address) {
        if (!allowed(actor, Permission.CREATE_STAFF)) return Status.DENIED;
        if (!validLogin(login) || !validName(name) || role == null || !validPassword(password, confirmation))
            return Status.INVALID_INPUT;
        return hashed(actor, Action.CREATE, 0, 0, login, name, role, password, address);
    }
    public Status rename(StaffPrincipal actor, long id, long version, String name, String address) {
        if (!allowed(actor, Permission.EDIT_STAFF)) return Status.DENIED;
        if (!validTarget(id, version) || !validName(name)) return Status.INVALID_INPUT;
        return submit(actor, new Command(Action.RENAME,id,version,null,name,null,null), address);
    }
    public Status changeRole(StaffPrincipal actor, long id, long version, StaffRole role, String address) {
        if (!allowed(actor, Permission.EDIT_STAFF)) return Status.DENIED;
        if (!validTarget(id,version) || role == null) return Status.INVALID_INPUT;
        if (actor.staffId() == id && role != StaffRole.ADMIN) return Status.DENIED;
        return submit(actor, new Command(Action.CHANGE_ROLE,id,version,null,null,role,null), address);
    }
    public Status deactivate(StaffPrincipal actor,long id,long version,String address) {
        if (!allowed(actor, Permission.DEACTIVATE_STAFF)) return Status.DENIED;
        if (!validTarget(id,version)) return Status.INVALID_INPUT;
        if (actor.staffId() == id) return Status.DENIED;
        return submit(actor, new Command(Action.DEACTIVATE,id,version,null,null,null,null), address);
    }
    public Status reactivate(StaffPrincipal actor,long id,long version,String password,String confirmation,String address) {
        if (!allowed(actor, Permission.REACTIVATE_STAFF)) return Status.DENIED;
        if (!validTarget(id,version) || !validPassword(password,confirmation)) return Status.INVALID_INPUT;
        return hashed(actor,Action.REACTIVATE,id,version,null,null,null,password,address);
    }
    public Status reset(StaffPrincipal actor,long id,long version,String password,String confirmation,String address) {
        if (!allowed(actor, Permission.RESET_STAFF_PASSWORD)) return Status.DENIED;
        if (!validTarget(id,version) || !validPassword(password,confirmation)) return Status.INVALID_INPUT;
        if (actor.staffId() == id) return Status.DENIED;
        return hashed(actor,Action.RESET_PASSWORD,id,version,null,null,null,password,address);
    }
    private boolean validLogin(String login) { return input.validateLoginId(login)==StaffInputPolicy.Result.VALID; }
    private boolean validName(String name) {
        return input.validateName(name)==StaffInputPolicy.Result.VALID &&
            name.codePoints().noneMatch(cp -> cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE);
    }
    private boolean validPassword(String pw,String confirmation) { return passwords.validateConfirmation(pw,confirmation)==PasswordPolicy.Result.VALID; }
    private static boolean validTarget(long id,long version) { return id>0 && version>0; }
    private Status hashed(StaffPrincipal actor,Action action,long id,long version,String login,String name,StaffRole role,String password,String address) {
        if (!available()) return Status.UNAVAILABLE;
        try (var permit=admission.acquire()) {
            if (action == Action.REACTIVATE) {
                var preparation = repository.prepareReactivation(actor,id,version,clock.instant());
                if (preparation.status() != Status.SUCCESS) return preparation.status();
                // Refuse unverifiable or unchanged old credentials. Reset via the separate admin path first.
                if (!hashes.isSupportedHash(preparation.previousHash())) return Status.INTERNAL_ERROR;
                if (hashes.matches(password, preparation.previousHash())) return Status.INVALID_INPUT;
            }
            // Hash outside DB transaction; only the PHC hash crosses the Repository boundary.
            String hash=hashes.encode(password);
            if (!hashes.isSupportedHash(hash)) return Status.INTERNAL_ERROR;
            return submit(actor,new Command(action,id,version,login,name,role,hash),address);
        } catch (AuthenticationAdmissionControl.Rejected rejected) {
            return rejected.reason()==AuthenticationAdmissionControl.Rejection.RATE_LIMIT ? Status.RATE_LIMIT : Status.BUSY;
        } catch (RuntimeException failure) { return Status.INTERNAL_ERROR; }
    }
    private Status submit(StaffPrincipal actor, Command command,String address) {
        if (!available()) return Status.UNAVAILABLE;
        java.time.Instant requested;
        try { requested=clock.instant(); }
        catch (RuntimeException failure) { return Status.INTERNAL_ERROR; }
        try { return java.util.Objects.requireNonNull(repository.change(actor,command,requested,address)); }
        catch (RuntimeException uncertain) { return Status.COMMIT_UNKNOWN; }
    }
}
