package jp.jobridge.attendance.service;

import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.QrCredentialRepository.*;
import jp.jobridge.attendance.repository.QrCredentialRepository;

/** DB非依存の資格変更計画。認証済み職員・信頼時刻・最新完全snapshotを呼出元が確立する。
 * staffIdは認可の証明ではない。planは書込許可ではなく、永続化契約の再検証対象。
 * 原文は返さず保持しない。生成・配布・結果照合の実行入口は後続。 */
public final class QrCredentialService {
    private final QrPunchPolicy policy=new QrPunchPolicy();
    private final QrTokenGenerator tokens=new QrTokenGenerator();
    public enum Decision { READY, INELIGIBLE, ALREADY_ACTIVE, NO_ACTIVE, INVALID_INPUT, INCONSISTENT, TOKEN_REUSED }
    public record Plan(Decision decision,Operation operation,long staffId,long userId,long userVersion,
                       long operationEpochMs,Active previous,String newHash) {
        public Plan {
            if(decision==null) throw new IllegalArgumentException("INVALID_CREDENTIAL_PLAN");
            if(decision==Decision.READY) {
                if(operation==null||staffId<=0||userId<=0||userVersion<=0||operationEpochMs<0
                        ||(operation==Operation.ISSUE)!=(previous==null)
                        ||previous!=null&&(previous.userId()!=userId||previous.issuedAtEpochMs()>operationEpochMs)
                        ||(operation==Operation.REVOKE ? newHash!=null : !QrCredentialRepository.isHash(newHash))
                        ||previous!=null&&previous.tokenHash().equals(newHash)) throw new IllegalArgumentException("INVALID_CREDENTIAL_PLAN");
            } else if(previous!=null||newHash!=null||staffId!=0||userId!=0||userVersion!=0||operationEpochMs!=0||operation!=null)
                throw new IllegalArgumentException("INVALID_REJECTED_PLAN");
        }
        @Override public String toString(){return "QrCredentialPlan["+decision+"]";}
    }
    private static Plan reject(Decision d){return new Plan(d,null,0,0,0,0,null,null);}
    /** active=null は最新ロック下で有効資格なしを確定済みの意味。不明は入力不可。
     * REISSUEは現有資格がある場合の置換。既に無効なら明示的ISSUEを選択する。 */
    public Plan plan(Operation op,User user,Active active,long staffId,long now,String newToken){
        if(op==null||user==null||staffId<=0||now<0) return reject(Decision.INVALID_INPUT);
        java.time.LocalDate date;
        try {date=policy.targetDate(now);} catch(IllegalArgumentException ex){return reject(Decision.INVALID_INPUT);}
        if(now<user.updatedAtEpochMs()||active!=null&&(active.userId()!=user.id()||active.issuedAtEpochMs()>now))
            return reject(Decision.INCONSISTENT);
        boolean eligible=policy.eligibleForIssue(user,date);
        if(active!=null&&(user.status()==UserStatus.GRADUATED||user.status()==UserStatus.ENDED)) return reject(Decision.INCONSISTENT); // 異常整合を自動修復しない
        if(op!=Operation.REVOKE&&!eligible) return reject(Decision.INELIGIBLE);
        if(op==Operation.ISSUE&&active!=null) return reject(Decision.ALREADY_ACTIVE);
        if(op!=Operation.ISSUE&&active==null) return reject(Decision.NO_ACTIVE);
        if(op==Operation.REVOKE ? newToken!=null : !tokens.validateFormat(newToken)) return reject(Decision.INVALID_INPUT);
        String hash=op==Operation.REVOKE?null:tokens.hash(newToken);
        if(active!=null&&active.tokenHash().equals(hash)) return reject(Decision.TOKEN_REUSED);
        return new Plan(Decision.READY,op,staffId,user.id(),user.version(),now,active,hash);
    }
}
