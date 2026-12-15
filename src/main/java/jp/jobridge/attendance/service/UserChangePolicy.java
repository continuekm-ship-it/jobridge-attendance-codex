package jp.jobridge.attendance.service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;

/**
 * DB非依存の登録・編集計画。永続化・確認トークン・成功通知を実行しない。
 * 呼出元は現在の認証を検証し、実書込時には正式ロック順で全入力を再取得・再判定する。
 * latest は対象利用者の全履歴中の最新（未来も含む）。activeQrIssuedAt は有効QRが
 * 0件ならnull、1件なら発行時刻。複数件・不明・読取失敗を0件として渡してはならない。
 * 旧状態への復帰に際し、この計画はQRを発行・再有効化しない。
 */
public final class UserChangePolicy {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private final UserInputPolicy inputPolicy = new UserInputPolicy();
    private final AuthorizationPolicy authorization = new AuthorizationPolicy();

    public enum Result { CREATE_PLAN, UPDATE_PLAN, UNCHANGED_PLAN, DENIED, INVALID_INPUT,
        NOT_FOUND, VERSION_CONFLICT, INCONSISTENT_STATE, CLOCK_REGRESSION, VERSION_OVERFLOW }
    public enum Confirmation { DUPLICATE_NAME, STATUS_CHANGE }
    public record Input(String name, String kana, LocalDate start, LocalDate end, UserStatus status) {
        @Override public String toString() { return "UserChangeInput[REDACTED]"; }
    }
    /** 計画であり成功結果ではない。confirmationが空でも実書込許可を意味しない。 */
    public record Plan(Result result, Input normalized, long nextVersion, Instant operationTime,
                       LocalDate historyDate, boolean revokeQr, boolean auditRequired,
                       Set<Confirmation> confirmations) {
        public Plan { confirmations = Set.copyOf(confirmations); }
        @Override public String toString() { return "UserChangePlan[" + result + "]"; }
    }

    public Plan planCreate(StaffPrincipal actor, Input input, Instant operationTime, boolean sameName) {
        if (!allowed(actor)) return reject(Result.DENIED);
        if (!valid(input) || !validInstant(operationTime)) return reject(Result.INVALID_INPUT);
        var confirmations = EnumSet.noneOf(Confirmation.class);
        if (sameName) confirmations.add(Confirmation.DUPLICATE_NAME);
        // 初回履歴は入力開始日ではなく操作時点のJST日付。
        return new Plan(Result.CREATE_PLAN, normalize(input), 1, operationTime, jstDate(operationTime),
                false, true, confirmations);
    }

    public Plan planUpdate(StaffPrincipal actor, User current, UserStatusHistory latest,
                           Long activeQrIssuedAt, long expectedVersion, Input input,
                           LocalDate requestedEffectiveDate, Instant operationTime, boolean sameNameOtherUser) {
        if (!allowed(actor)) return reject(Result.DENIED);
        if (expectedVersion <= 0 || !valid(input) || !validInstant(operationTime))
            return reject(Result.INVALID_INPUT);
        if (current == null) return reject(Result.NOT_FOUND);
        if (expectedVersion != current.version()) return reject(Result.VERSION_CONFLICT);
        // 変更なしでも先に履歴・現在値・QRの整合を確認する。
        if (!consistent(current, latest) || (terminal(current.status()) && activeQrIssuedAt != null))
            return reject(Result.INCONSISTENT_STATE);
        LocalDate today = jstDate(operationTime);
        long now = operationTime.toEpochMilli();
        if (latest.effectiveFromDate().isAfter(today) || latest.recordedAtEpochMs() > now
                || current.updatedAtEpochMs() > now || (activeQrIssuedAt != null && activeQrIssuedAt > now))
            return reject(Result.CLOCK_REGRESSION);
        if (requestedEffectiveDate != null && !today.equals(requestedEffectiveDate))
            return reject(Result.INVALID_INPUT);
        Input normalized = normalize(input);
        boolean nameChanged = !Objects.equals(current.name(), normalized.name());
        boolean kanaChanged = !Objects.equals(current.nameKana(), normalized.kana());
        boolean statusChanged = current.status() != normalized.status();
        boolean periodChanged = !current.enrollmentStartDate().equals(normalized.start())
                || !Objects.equals(current.enrollmentEndDate(), normalized.end());
        var confirmations = EnumSet.noneOf(Confirmation.class);
        if (nameChanged && sameNameOtherUser) confirmations.add(Confirmation.DUPLICATE_NAME);
        if (statusChanged) confirmations.add(Confirmation.STATUS_CHANGE);
        if (!nameChanged && !kanaChanged && !statusChanged && !periodChanged)
            return new Plan(Result.UNCHANGED_PLAN, normalized, current.version(), operationTime,
                    null, false, true, confirmations);
        if (current.version() == Long.MAX_VALUE) return reject(Result.VERSION_OVERFLOW);
        boolean history = statusChanged || periodChanged;
        boolean revoke = statusChanged && terminal(normalized.status()) && activeQrIssuedAt != null;
        return new Plan(Result.UPDATE_PLAN, normalized, current.version() + 1, operationTime,
                history ? today : null, revoke, true, confirmations);
    }

    private boolean allowed(StaffPrincipal actor) {
        return actor != null && actor.staffId() > 0 && actor.authVersion() > 0
                && authorization.isAllowed(ActorType.STAFF, actor.role(), actor.mustChangePassword(), Permission.MANAGE_USERS);
    }
    private boolean valid(Input input) {
        return input != null && input.status() != null
                && inputPolicy.validateName(input.name()) == UserInputPolicy.Result.VALID
                && inputPolicy.validateKana(input.kana()) == UserInputPolicy.Result.VALID
                && inputPolicy.validatePeriod(input.start(), input.end()) == UserInputPolicy.Result.VALID;
    }
    private Input normalize(Input input) {
        return new Input(inputPolicy.normalizeName(input.name()), inputPolicy.normalizeKana(input.kana()),
                input.start(), input.end(), input.status());
    }
    private static boolean consistent(User current, UserStatusHistory latest) {
        return latest != null && latest.userId() == current.id() && latest.status() == current.status()
                && latest.enrollmentStartDate().equals(current.enrollmentStartDate())
                && Objects.equals(latest.enrollmentEndDate(), current.enrollmentEndDate())
                && latest.recordedAtEpochMs() >= current.createdAtEpochMs()
                && latest.recordedAtEpochMs() <= current.updatedAtEpochMs();
    }
    private static boolean terminal(UserStatus status) {
        return status == UserStatus.GRADUATED || status == UserStatus.ENDED;
    }
    private static LocalDate jstDate(Instant instant) { return instant.atZone(JST).toLocalDate(); }
    private static boolean validInstant(Instant instant) {
        if (instant == null) return false;
        try { instant.toEpochMilli(); jstDate(instant); return true; }
        catch (java.time.DateTimeException | ArithmeticException invalid) { return false; }
    }
    private static Plan reject(Result result) {
        return new Plan(result, null, 0, null, null, false, false, Set.of());
    }
}
