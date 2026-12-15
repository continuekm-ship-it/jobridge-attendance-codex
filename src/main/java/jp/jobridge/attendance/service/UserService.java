package jp.jobridge.attendance.service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import jp.jobridge.attendance.dto.UserManagementResult.*;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.repository.UserRepository.SearchCriteria;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.UserRegistrationTokenStore;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Operation;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Decision;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Claim;
import jp.jobridge.attendance.service.UserChangePolicy.Input;
import jp.jobridge.attendance.service.UserChangePolicy.Plan;

/** DB非依存のService接続。HTTP/CSRFは既存フィルタ側、実書込の再認可はRepository側。 */
public final class UserService {
    private final UserRepository repository;
    private final SessionService sessions;
    private final Clock clock;
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();
    private final UserInputPolicy input = new UserInputPolicy();
    private final UserChangePolicy policy = new UserChangePolicy();
    public UserService(UserRepository repository, SessionService sessions, Clock clock) {
        this.repository = repository;
        this.sessions = Objects.requireNonNull(sessions);
        this.clock = Objects.requireNonNull(clock);
    }
    public boolean available() { return repository != null; }
    private UserRegistrationTokenStore store(SessionService.Handle handle, StaffPrincipal actor) {
        return sessions.userTokens(handle, actor);
    }
    private boolean authorized(SessionService.Handle handle, StaffPrincipal actor) {
        return actor != null && actor.staffId() > 0 && actor.authVersion() > 0
                && authorization.isAllowed(ActorType.STAFF, actor.role(), actor.mustChangePassword(), Permission.MANAGE_USERS)
                && sessions.validate(handle, actor, false) != null;
    }
    public Listing search(SessionService.Handle handle, StaffPrincipal actor, String query, UserStatus status, long page) {
        try {
            if (!authorized(handle, actor)) return Listing.failure(Status.DENIED);
            if (input.validateSearch(query) != UserInputPolicy.Result.VALID || page < 1
                    || page - 1 > Long.MAX_VALUE / UserRepository.PAGE_SIZE) return Listing.failure(Status.INVALID_INPUT);
            if (!available()) return Listing.failure(Status.UNAVAILABLE);
            String value = input.normalizeKana(query);
            String pattern = value == null ? null : "%" + value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            Listing out = Objects.requireNonNull(repository.search(actor, new SearchCriteria(pattern, status, page), clock.instant()));
            if (out.status() != Status.SUCCESS) return Listing.failure(readFailure(out.status()));
            long max = out.total() == 0 ? 1 : (out.total() - 1) / UserRepository.PAGE_SIZE + 1;
            long expectedPage = Math.min(page, max);
            long expectedSize = Math.min(UserRepository.PAGE_SIZE, out.total() - (expectedPage - 1) * UserRepository.PAGE_SIZE);
            var ids = new HashSet<Long>();
            if (out.page() != expectedPage || out.users().size() != expectedSize
                    || out.users().stream().anyMatch(u -> !ids.add(u.id()) || (status != null && u.status() != status)))
                return Listing.failure(Status.INTERNAL_ERROR);
            return sessions.validate(handle, actor, false) == null ? Listing.failure(Status.DENIED) : out;
        } catch (RuntimeException failure) { return Listing.failure(Status.INTERNAL_ERROR); }
    }
    public Listing initialList(SessionService.Handle handle, StaffPrincipal actor) {
        return search(handle, actor, null, UserStatus.ACTIVE, 1);
    }
    public Detail getDetail(SessionService.Handle handle, StaffPrincipal actor, long userId) {
        try {
            if (!authorized(handle, actor)) return Detail.failure(Status.DENIED);
            if (userId <= 0) return Detail.failure(Status.INVALID_INPUT);
            if (!available()) return Detail.failure(Status.UNAVAILABLE);
            Detail out = Objects.requireNonNull(repository.detail(actor, userId, clock.instant()));
            if (out.status() != Status.SUCCESS) return Detail.failure(readFailure(out.status()));
            var ids = new HashSet<Long>();
            if (out.user().id() != userId || out.histories().stream().anyMatch(h -> h.userId() != userId || !ids.add(h.id())))
                return Detail.failure(Status.INTERNAL_ERROR);
            return sessions.validate(handle, actor, false) == null ? Detail.failure(Status.DENIED) : out;
        } catch (RuntimeException failure) { return Detail.failure(Status.INTERNAL_ERROR); }
    }
    private static Status readFailure(Status status) {
        return switch(status) { case DENIED, NOT_FOUND, UNAVAILABLE, INVALID_INPUT -> status; default -> Status.INTERNAL_ERROR; };
    }
    public Issued issue(SessionService.Handle handle, StaffPrincipal actor) {
        try {
            var s = store(handle, actor);
            if (s == null) return new Issued(Status.DENIED, null);
            if (!available()) return new Issued(Status.UNAVAILABLE, null);
            var issued = s.issue(handle, actor);
            return new Issued(tokenStatus(issued.status()), issued.token());
        } catch (RuntimeException failure) { return new Issued(Status.INTERNAL_ERROR, null); }
    }
    /** 入力の理由/確認フラグはHTTPから受けない。確認と送信を明示分離。 */
    public enum Step { INSPECT, CONFIRM, SUBMIT }
    public Mutation createUser(SessionService.Handle handle, StaffPrincipal actor, String token,
                               Input value, Step step, String address) {
        return mutate(handle, actor, token, Operation.CREATE, 0, 0, value, null, step, address);
    }
    public Mutation updateUser(SessionService.Handle handle, StaffPrincipal actor, String token,
                               long userId, long version, Input value, LocalDate effective, Step step, String address) {
        return mutate(handle, actor, token, Operation.UPDATE, userId, version, value, effective, step, address);
    }
    private Binding command(Operation op, long id, long version, Input v, LocalDate date) {
        if (v == null || v.status() == null || input.validateName(v.name()) != UserInputPolicy.Result.VALID
                || input.validateKana(v.kana()) != UserInputPolicy.Result.VALID
                || input.validatePeriod(v.start(), v.end()) != UserInputPolicy.Result.VALID)
            throw new IllegalArgumentException("INVALID_USER_INPUT");
        return new Binding(op, id, version, new Input(input.normalizeName(v.name()), input.normalizeKana(v.kana()),
                v.start(), v.end(), v.status()), date, Set.of());
    }
    private Mutation mutate(SessionService.Handle handle, StaffPrincipal actor, String token, Operation op,
                            long id, long version, Input value, LocalDate date, Step step, String address) {
        try {
            var s = store(handle, actor);
            if (s == null) return Mutation.of(Status.DENIED);
            if (step == null) return Mutation.of(Status.INVALID_INPUT);
            Binding cmd;
            try { cmd = command(op,id,version,value,date); }
            catch (IllegalArgumentException invalid) { return Mutation.of(Status.INVALID_INPUT); }
            if (!available()) return Mutation.of(Status.UNAVAILABLE);
            // 同一処理の再送を先に照合。登録後の同名判定や更新後のversionは再計算しない。
            Decision prior = s.replay(handle, actor, token, cmd);
            Mutation replay = terminal(prior);
            if (replay != null) return replay;
            // 確認画面の前に確認要求を発行していなければ確認済みにしない。
            if (step == Step.CONFIRM && prior.status() == UserRegistrationTokenStore.Status.ISSUED)
                return Mutation.of(Status.TOKEN_REJECTED);
            var preview = Objects.requireNonNull(repository.preview(actor, cmd, clock.instant()));
            // preview中に他要求が確定した場合も、再送結果を優先する。
            if (sessions.validate(handle, actor, false) == null) return Mutation.of(Status.DENIED);
            replay = terminal(s.replay(handle, actor, token, cmd));
            if (replay != null) return replay;
            if (preview.status() != Status.READY) return Mutation.of(previewFailure(preview.status()));
            Plan plan;
            if (op == Operation.CREATE) {
                if (preview.current() != null || preview.latest() != null || preview.activeQrCount() != 0)
                    return Mutation.of(Status.INCONSISTENT_STATE);
                plan = policy.planCreate(actor, cmd.input(), clock.instant(), preview.sameName());
            } else {
                if (preview.activeQrCount() > 1 || (preview.current() != null && preview.current().id() != id)
                        || (preview.current() == null && (preview.latest() != null || preview.activeQrCount() != 0)))
                    return Mutation.of(Status.INCONSISTENT_STATE);
                plan = policy.planUpdate(actor, preview.current(), preview.latest(), preview.activeQrIssuedAt(),
                        version, cmd.input(), date, clock.instant(), preview.sameName());
            }
            switch (plan.result()) {
                case CREATE_PLAN, UPDATE_PLAN, UNCHANGED_PLAN -> { }
                default -> { return Mutation.of(planFailure(plan.result())); }
            }
            var binding = new Binding(op,id,version,plan.normalized(),date,plan.confirmations());
            Decision inspected = s.inspect(handle, actor, token, binding);
            if (inspected.status() == UserRegistrationTokenStore.Status.MISMATCH)
                return Mutation.of(Status.RECONFIRM_REQUIRED);
            replay = terminal(inspected);
            if (replay != null) return replay;
            if (step == Step.INSPECT || (step == Step.SUBMIT && inspected.status() == UserRegistrationTokenStore.Status.CONFIRMATION_REQUIRED))
                return pending(inspected, plan);
            if (step == Step.CONFIRM) return pending(s.confirm(handle,actor,token,binding),plan);
            Decision claim = s.claim(handle,actor,token,binding);
            if (claim.status() != UserRegistrationTokenStore.Status.CLAIMED) return pending(claim,plan);
            return write(s,claim.claim(),handle,actor,binding,address);
        } catch (RuntimeException failure) { return Mutation.of(Status.INTERNAL_ERROR); }
    }
    private Mutation write(UserRegistrationTokenStore s, Claim claim, SessionService.Handle handle,
                           StaffPrincipal actor, Binding binding, String address) {
        // 書込呼出前の障害は未開始。書込呼出後は不明扱い（自動再試行なし）。
        java.time.Instant requested;
        try {
            if (sessions.validate(handle,actor,false) == null) {
                s.markRolledBack(claim); return Mutation.of(Status.DENIED);
            }
            requested = clock.instant();
        } catch (RuntimeException failure) {
            s.markRolledBack(claim); return Mutation.of(Status.NOT_STARTED);
        }
        UserRepository.WriteResult out;
        try { out = Objects.requireNonNull(repository.change(actor,binding,requested,address)); }
        catch (RuntimeException failure) { return uncertain(s,claim,handle,Status.COMMIT_UNKNOWN); }
        if (out.status() == Status.COMMIT_UNKNOWN || out.status() == Status.COMMITTED_UNSAFE)
            return uncertain(s,claim,handle,out.status());
        if (out.status() == Status.CREATED || out.status() == Status.UPDATED || out.status() == Status.UNCHANGED) {
            if ((binding.operation() == Operation.CREATE) != (out.status() == Status.CREATED)
                    || (binding.operation() == Operation.UPDATE && out.userId() != binding.targetId()))
                return uncertain(s,claim,handle,Status.COMMITTED_UNSAFE);
            try { s.complete(claim,out.userId()); }
            catch (RuntimeException failure) { return uncertain(s,claim,handle,Status.COMMITTED_UNSAFE); }
            try {
                if (sessions.validate(handle,actor,false) != null)
                    return new Mutation(out.status(),out.userId(),Set.of());
            } catch (RuntimeException failure) { /* commit済みだが安全な通知不可 */ }
            s.invalidate(); sessions.invalidate(handle); return Mutation.of(Status.COMMITTED_UNSAFE);
        }
        try { s.markRolledBack(claim); return Mutation.of(out.status()); }
        catch (RuntimeException failure) { return uncertain(s,claim,handle,Status.COMMIT_UNKNOWN); }
    }
    private Mutation uncertain(UserRegistrationTokenStore s, Claim claim, SessionService.Handle handle, Status status) {
        try { s.markUnknown(claim); }
        catch (RuntimeException failure) { s.invalidate(); sessions.invalidate(handle); }
        return Mutation.of(status);
    }
    private static Status previewFailure(Status status) {
        return switch(status) { case DENIED, NOT_FOUND, UNAVAILABLE, INVALID_INPUT, CONFLICT,
            INCONSISTENT_STATE, CLOCK_REGRESSION, VERSION_OVERFLOW -> status; default -> Status.INTERNAL_ERROR; };
    }
    private static Status planFailure(UserChangePolicy.Result result) {
        return switch(result) { case DENIED -> Status.DENIED; case INVALID_INPUT -> Status.INVALID_INPUT;
            case NOT_FOUND -> Status.NOT_FOUND; case VERSION_CONFLICT -> Status.CONFLICT;
            case INCONSISTENT_STATE -> Status.INCONSISTENT_STATE; case CLOCK_REGRESSION -> Status.CLOCK_REGRESSION;
            case VERSION_OVERFLOW -> Status.VERSION_OVERFLOW; default -> Status.INTERNAL_ERROR; };
    }
    private static Mutation terminal(Decision d) {
        return switch(d.status()) {
            case ISSUED, READY, CONFIRMATION_REQUIRED, CONFIRMED -> null;
            case COMPLETED -> new Mutation(Status.ALREADY_COMPLETED,d.userId(),Set.of());
            default -> Mutation.of(tokenStatus(d.status()));
        };
    }
    private static Mutation pending(Decision d, Plan plan) {
        Mutation terminal = terminal(d);
        if (terminal != null) return terminal;
        return d.status() == UserRegistrationTokenStore.Status.CONFIRMATION_REQUIRED
                ? new Mutation(Status.CONFIRMATION_REQUIRED,null,plan.confirmations()) : Mutation.of(tokenStatus(d.status()));
    }
    private static Status tokenStatus(UserRegistrationTokenStore.Status s) {
        return switch(s) {
            case ISSUED -> Status.ISSUED; case READY -> Status.READY; case CONFIRMED -> Status.CONFIRMED;
            case CONFIRMATION_REQUIRED -> Status.CONFIRMATION_REQUIRED; case PROCESSING -> Status.PROCESSING;
            case ROLLED_BACK -> Status.ROLLED_BACK; case UNKNOWN -> Status.COMMIT_UNKNOWN;
            case DENIED, CLOSED -> Status.DENIED; case CAPACITY -> Status.CAPACITY;
            case MISMATCH, EXPIRED_OR_MISSING -> Status.TOKEN_REJECTED; default -> Status.INTERNAL_ERROR;
        };
    }
}
