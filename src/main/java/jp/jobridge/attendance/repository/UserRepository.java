package jp.jobridge.attendance.repository;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import jp.jobridge.attendance.dto.UserManagementResult.*;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding;

/** 模擬契約のみ。Spring登録・SQL許可・DB接続は行わない。 */
public interface UserRepository {
    int PAGE_SIZE = 20;
    /** nullのstatusは全状態。likePatternはESCAPE '!'用の値（SQL断片ではない）。 */
    record SearchCriteria(String likePattern, UserStatus status, long requestedPage) {
        public SearchCriteria {
            if (requestedPage < 1 || requestedPage - 1 > Long.MAX_VALUE / PAGE_SIZE)
                throw new IllegalArgumentException("INVALID_USER_PAGE");
        }
        @Override public String toString() { return "UserSearchCriteria[REDACTED]"; }
    }
    /** READYの場合のみ使用。latestは未来を含む最新履歴。QR複数/不明は拒否。 */
    record Preview(Status status, User current, UserStatusHistory latest,
                   int activeQrCount, Long activeQrIssuedAt, boolean sameName) {
        public Preview {
            if (status == null || activeQrCount < 0
                    || (status == Status.READY && ((activeQrCount == 1) != (activeQrIssuedAt != null)))
                    || (status != Status.READY && (current != null || latest != null || activeQrCount != 0
                        || activeQrIssuedAt != null || sameName)))
                throw new IllegalArgumentException("INVALID_USER_PREVIEW");
        }
        public static Preview failure(Status status) { return new Preview(status, null, null, 0, null, false); }
        @Override public String toString() { return "UserPreview[" + status + "]"; }
    }
    /** 成功は全必要処理・監査・commit確定後のみ。結果不明と未開始を混同しない。 */
    record WriteResult(Status status, Long userId) {
        public WriteResult {
            if (!Set.of(Status.CREATED, Status.UPDATED, Status.UNCHANGED, Status.DENIED,
                    Status.INVALID_INPUT, Status.NOT_FOUND, Status.CONFLICT, Status.INCONSISTENT_STATE,
                    Status.CLOCK_REGRESSION, Status.VERSION_OVERFLOW, Status.RECONFIRM_REQUIRED,
                    Status.NOT_STARTED, Status.ROLLED_BACK, Status.COMMIT_UNKNOWN, Status.COMMITTED_UNSAFE).contains(status)
                    || ((status == Status.CREATED || status == Status.UPDATED || status == Status.UNCHANGED) != (userId != null))
                    || (userId != null && userId <= 0)) throw new IllegalArgumentException("INVALID_USER_WRITE_RESULT");
        }
        @Override public String toString() { return "UserWriteResult[" + status + "]"; }
    }
    /** 認可再確認、同一RR snapshotでcount/search、範囲補正、固定順序・20件上限。 */
    Listing search(StaffPrincipal actor, SearchCriteria criteria, Instant requested);
    /** 認可再確認、対象と履歴を同一snapshotから取得。現在値で過去を補完しない。 */
    Detail detail(StaffPrincipal actor, long userId, Instant requested);
    /** 読取のみ。正規化入力で同名検索、編集は自分を除外。理由はServiceで判定。 */
    Preview preview(StaffPrincipal actor, Binding command, Instant requested);
    /** 職員再認可→利用者→QR→履歴/ログの正式順序、最新読取、version・確認理由を
     * 再検証しUserChangePolicyで再計画。操作時刻はロック後に取得。確認変更時は書込なし。
     * users、QR無効化、履歴、成功監査を同一tx。UNCHANGEDも監査必須。
     * rollback確定時のみ確定失敗、例外/commit不明時は再実行禁止。
     * Bindingの理由はサーバー側で確保済み。Service呼出直前のセッション確認を代替しない。
     * 実DB・SQL・競合・セッション同時失効は後続の正式GATE/ITで検証する。 */
    WriteResult change(StaffPrincipal actor, Binding confirmed, Instant requested, String sourceAddress);
}
