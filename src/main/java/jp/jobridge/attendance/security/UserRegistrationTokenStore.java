package jp.jobridge.attendance.security;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.UserChangePolicy;
import jp.jobridge.attendance.service.UserInputPolicy;

/**
 * セッション単位の登録・編集確認と一回限りの処理確保。DB・HTTP操作なし。
 * 呼出元は認証・SessionService.validate・CSRFを別途成立させ、同じHandleに
 * このStoreを原子的に一つだけ関連付ける。失効時は破棄する。
 * Bindingはサーバー側の正規化・業務再判定から作る。クライアントの理由や
 * 確認フラグを信用しない。書込直前にも正式ロック下で条件を再検証する。
 */
public final class UserRegistrationTokenStore {
    private static final int LIMIT = 10;
    private static final Duration TTL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();
    private final SessionService sessions;
    private final SessionService.Handle handle;
    private final StaffPrincipal owner;
    private final Clock clock;
    private final Map<String, Entry> entries = new HashMap<>();
    private Instant lastObserved;
    private boolean closed;

    public enum Operation { CREATE, UPDATE }
    public enum Status { ISSUED, READY, CONFIRMATION_REQUIRED, CONFIRMED, CLAIMED,
        PROCESSING, COMPLETED, ROLLED_BACK, UNKNOWN, DENIED, EXPIRED_OR_MISSING,
        MISMATCH, CAPACITY, CLOSED, INVALID_STATE }
    private enum Phase { UNUSED, WAITING, READY, PROCESSING, COMPLETED, ROLLED_BACK, UNKNOWN }

    /** 正規化された全入力・対象・version・確認理由を保持。診断出力では非表示。 */
    public record Binding(Operation operation, long targetId, long expectedVersion,
            UserChangePolicy.Input input, LocalDate requestedEffectiveDate,
            Set<UserChangePolicy.Confirmation> reasons) {
        public Binding {
            var policy = new UserInputPolicy();
            if (operation == null || input == null || input.status() == null || reasons == null
                    || (operation == Operation.CREATE && (targetId != 0 || expectedVersion != 0 || requestedEffectiveDate != null))
                    || (operation == Operation.UPDATE && (targetId <= 0 || expectedVersion <= 0))
                    || policy.validateName(input.name()) != UserInputPolicy.Result.VALID
                    || policy.validateKana(input.kana()) != UserInputPolicy.Result.VALID
                    || policy.validatePeriod(input.start(), input.end()) != UserInputPolicy.Result.VALID
                    || !Objects.equals(input.name(), policy.normalizeName(input.name()))
                    || !Objects.equals(input.kana(), policy.normalizeKana(input.kana()))) {
                throw new IllegalArgumentException("INVALID_USER_TOKEN_BINDING");
            }
            reasons = Set.copyOf(reasons);
            if (operation == Operation.CREATE && reasons.contains(UserChangePolicy.Confirmation.STATUS_CHANGE))
                throw new IllegalArgumentException("INVALID_CREATE_CONFIRMATION");
        }
        @Override public String toString() { return "UserTokenBinding[REDACTED]"; }
    }
    public record Issued(Status status, String token) {
        @Override public String toString() { return "UserTokenIssued[" + status + "]"; }
    }
    /** 処理を取得したサーバー側だけが保持する能力値。HTTPには返さない。 */
    public static final class Claim {
        private Claim() {}
        @Override public String toString() { return "UserTokenClaim[REDACTED]"; }
    }
    public record Decision(Status status, Claim claim, Long userId) {
        @Override public String toString() { return "UserTokenDecision[" + status + "]"; }
    }
    private static final class Entry {
        final Instant expires;
        Phase phase = Phase.UNUSED;
        Binding binding;
        Claim claim;
        Long userId;
        Entry(Instant expires) { this.expires = expires; }
    }

    public UserRegistrationTokenStore(SessionService sessions, SessionService.Handle handle,
            StaffPrincipal owner, Clock clock) {
        this.sessions = Objects.requireNonNull(sessions);
        this.handle = Objects.requireNonNull(handle);
        this.clock = Objects.requireNonNull(clock);
        if (!allowed(owner)) throw new IllegalArgumentException("INVALID_USER_TOKEN_OWNER");
        this.owner = owner;
    }
    private static boolean allowed(StaffPrincipal principal) {
        return principal != null && principal.staffId() > 0 && principal.authVersion() > 0
                && new AuthorizationPolicy().isAllowed(ActorType.STAFF, principal.role(),
                    principal.mustChangePassword(), Permission.MANAGE_USERS);
    }
    private boolean matches(SessionService.Handle supplied, StaffPrincipal actor) {
        return handle == supplied && owner.equals(actor) && allowed(actor);
    }
    /** 期限は発行時から固定。逆行を検出したStoreは復活させない。 */
    private Instant now() {
        if (closed) return null;
        // Handle失効後は、既に取得済みのStoreも新規処理を受け付けない。
        if (!sessions.hasLiveHandle(handle, owner)) { closed = true; return null; }
        Instant value = clock.instant();
        if (lastObserved != null && value.isBefore(lastObserved)) {
            closed = true;
            return null;
        }
        lastObserved = value;
        return value;
    }
    private void expire(Instant now) {
        entries.values().removeIf(e -> e.phase != Phase.PROCESSING && !now.isBefore(e.expires));
    }
    public synchronized Issued issue(SessionService.Handle supplied, StaffPrincipal actor) {
        if (!matches(supplied, actor)) return new Issued(Status.DENIED, null);
        Instant now = now();
        if (now == null) return new Issued(Status.CLOSED, null);
        expire(now);
        if (entries.size() >= LIMIT) return new Issued(Status.CAPACITY, null);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        if (entries.containsKey(token)) return new Issued(Status.INVALID_STATE, null);
        entries.put(token, new Entry(now.plus(TTL)));
        return new Issued(Status.ISSUED, token);
    }
    /** 既処理要求の照合。理由はサーバー保持値を用い、再計算・クライアント入力しない。
     * 未確定の要求は後続の最新業務判定とinspect/confirm/claimが必須。 */
    public synchronized Decision replay(SessionService.Handle supplied, StaffPrincipal actor,
            String token, Binding command) {
        if (!matches(supplied, actor)) return result(Status.DENIED);
        Instant now = now();
        if (now == null) return result(Status.CLOSED);
        expire(now);
        Entry e = token == null || token.length() != 43 ? null : entries.get(token);
        if (e == null || !now.isBefore(e.expires)) return result(Status.EXPIRED_OR_MISSING);
        if (command == null) return result(Status.MISMATCH);
        Binding old = e.binding;
        if (old != null && (old.operation() != command.operation()
                || old.targetId() != command.targetId() || old.expectedVersion() != command.expectedVersion()
                || !old.input().equals(command.input())
                || !Objects.equals(old.requestedEffectiveDate(), command.requestedEffectiveDate())))
            return result(Status.MISMATCH);
        return switch (e.phase) {
            case COMPLETED -> new Decision(Status.COMPLETED, null, e.userId);
            case PROCESSING -> result(Status.PROCESSING);
            case ROLLED_BACK -> result(Status.ROLLED_BACK);
            case UNKNOWN -> result(Status.UNKNOWN);
            case UNUSED -> result(Status.ISSUED);
            case WAITING -> result(Status.CONFIRMATION_REQUIRED);
            case READY -> result(Status.READY);
        };
    }
    private static Decision result(Status status) { return new Decision(status, null, null); }
    private enum Step { INSPECT, CONFIRM, CLAIM }
    public synchronized Decision inspect(SessionService.Handle supplied, StaffPrincipal actor, String token, Binding binding) {
        return step(supplied, actor, token, binding, Step.INSPECT);
    }
    public synchronized Decision confirm(SessionService.Handle supplied, StaffPrincipal actor, String token, Binding binding) {
        return step(supplied, actor, token, binding, Step.CONFIRM);
    }
    public synchronized Decision claim(SessionService.Handle supplied, StaffPrincipal actor, String token, Binding binding) {
        return step(supplied, actor, token, binding, Step.CLAIM);
    }
    private Decision step(SessionService.Handle supplied, StaffPrincipal actor, String token, Binding binding, Step step) {
        if (!matches(supplied, actor)) return result(Status.DENIED);
        Instant now = now();
        if (now == null) return result(Status.CLOSED);
        expire(now);
        Entry entry = token == null || token.length() != 43 ? null : entries.get(token);
        if (entry == null || !now.isBefore(entry.expires)) return result(Status.EXPIRED_OR_MISSING);
        if (binding == null || (entry.binding != null && !entry.binding.equals(binding))) return result(Status.MISMATCH);
        if (entry.phase == Phase.UNUSED) {
            if (step != Step.INSPECT) return result(Status.INVALID_STATE);
            entry.binding = binding;
            entry.phase = binding.reasons().isEmpty() ? Phase.READY : Phase.WAITING;
        }
        return switch (entry.phase) {
            case WAITING -> {
                if (step == Step.CONFIRM) {
                    entry.phase = Phase.READY;
                    yield result(Status.CONFIRMED);
                }
                yield result(Status.CONFIRMATION_REQUIRED);
            }
            case READY -> {
                if (step == Step.CLAIM) {
                    entry.claim = new Claim();
                    entry.phase = Phase.PROCESSING;
                    yield new Decision(Status.CLAIMED, entry.claim, null);
                }
                yield result(step == Step.CONFIRM ? Status.CONFIRMED : Status.READY);
            }
            case PROCESSING -> result(Status.PROCESSING);
            case COMPLETED -> new Decision(Status.COMPLETED, null, entry.userId);
            case ROLLED_BACK -> result(Status.ROLLED_BACK);
            case UNKNOWN -> result(Status.UNKNOWN);
            case UNUSED -> result(Status.INVALID_STATE);
        };
    }
    private Entry processing(Claim claim) {
        if (claim != null) for (Entry e : entries.values())
            if (e.phase == Phase.PROCESSING && e.claim == claim) return e;
        throw new IllegalStateException("INVALID_USER_TOKEN_CLAIM");
    }
    /** 確実なcommit確認後のみ。期限後も処理中の結果は確定できるが再提示はしない。 */
    public synchronized void complete(Claim claim, long userId) {
        Entry entry = processing(claim);
        if (userId <= 0 || (entry.binding.operation() == Operation.UPDATE && entry.binding.targetId() != userId))
            throw new IllegalArgumentException("INVALID_USER_TOKEN_RESULT");
        entry.userId = userId;
        entry.claim = null;
        entry.phase = Phase.COMPLETED;
    }
    /** 全rollbackまたは書込未開始が確実な場合のみ。元トークンは再利用させない。 */
    public synchronized void markRolledBack(Claim claim) {
        Entry entry = processing(claim);
        entry.claim = null;
        entry.phase = Phase.ROLLED_BACK;
    }
    /** 結果不明/commit後基盤障害時。新規処理を封じ、操作元Handleを失効させる。 */
    public synchronized void markUnknown(Claim claim) {
        Entry entry = processing(claim);
        entry.claim = null;
        entry.phase = Phase.UNKNOWN;
        closed = true;
        sessions.invalidate(handle);
    }
    /** HTTPセッション失効時の呼出元契約。進行中claimの結果確定は妨げない。 */
    public synchronized void invalidate() {
        closed = true;
    }
}
