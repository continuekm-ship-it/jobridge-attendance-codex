package jp.jobridge.attendance.service;

import jp.jobridge.attendance.model.Terminal;
import jp.jobridge.attendance.repository.TerminalRepository.*;

/** DB非依存の変更計画。実行・認可・原文配布の入口はない。
 * REGISTER/REISSUEの交換時はStoreの単回claimと同じintentを必要とする後続契約。
 * 最新ロック下の再判定とcommit確認を省略できない。guardは本計画の変更対象外。 */
public final class TerminalRegistrationService {
    private final TerminalAuthenticationService auth=new TerminalAuthenticationService();
    public enum Decision { READY, DENIED, INVALID_INPUT, STALE_OR_MISSING, ALREADY_REVOKED, CLOCK_INVALID, TOKEN_REUSED }
    public record Plan(Decision decision,Intent intent,Terminal previous,long now,long newVersion,Long expiresAt,String newHash){
        public Plan {
            if(decision==null)throw new IllegalArgumentException("INVALID_TERMINAL_PLAN");
            if(decision==Decision.READY){
                if(intent==null||now<0||newVersion<=0||(intent.operation()==Operation.REGISTER?previous!=null||newVersion!=1:
                        previous==null||previous.id()!=intent.terminalId()||previous.version()!=intent.expectedVersion()||previous.version()==Long.MAX_VALUE||newVersion!=previous.version()+1||now<previous.issuedAtEpochMs()||previous.revokedAtEpochMs()!=null&&now<previous.revokedAtEpochMs())
                        ||(intent.operation()==Operation.REVOKE?(previous==null||!previous.active()||expiresAt!=null||newHash!=null):
                        expiresAt==null||expiresAt<=now||expiresAt-now!=TerminalAuthenticationService.LIFETIME_MS||!Terminal.validHash(newHash)||previous!=null&&previous.tokenHash().equals(newHash)))
                    throw new IllegalArgumentException("INVALID_TERMINAL_PLAN");
            }else if(intent!=null||previous!=null||now!=0||newVersion!=0||expiresAt!=null||newHash!=null)throw new IllegalArgumentException("INVALID_REJECTED_PLAN");
        }
        @Override public String toString(){return "TerminalPlan["+decision+"]";}
    }
    private static Plan reject(Decision d){return new Plan(d,null,null,0,0,null,null);}
    /** previous=null は新規登録対象を確定済みの場合のみ。REISSUEは明示操作で旧資格を置換する。 */
    public Plan plan(Intent intent,AdminSnapshot admin,Terminal previous,long now,String token){
        if(intent==null)return reject(Decision.INVALID_INPUT);
        if(!intent.authorizedBy(admin))return reject(Decision.DENIED);
        if(now<0)return reject(Decision.CLOCK_INVALID);
        if(intent.operation()==Operation.REGISTER?previous!=null:previous==null||previous.id()!=intent.terminalId()||previous.version()!=intent.expectedVersion())return reject(Decision.STALE_OR_MISSING);
        if(previous!=null&&(now<previous.issuedAtEpochMs()||previous.revokedAtEpochMs()!=null&&now<previous.revokedAtEpochMs()))return reject(Decision.CLOCK_INVALID);
        if(previous!=null&&previous.version()==Long.MAX_VALUE)return reject(Decision.STALE_OR_MISSING);
        long version=previous==null?1:previous.version()+1;
        if(intent.operation()==Operation.REVOKE){
            if(token!=null||!previous.terminalName().equals(intent.terminalName()))return reject(Decision.INVALID_INPUT);
            if(!previous.active())return reject(Decision.ALREADY_REVOKED);
            return new Plan(Decision.READY,intent,previous,now,version,null,null);
        }
        if(!auth.validFormat(token))return reject(Decision.INVALID_INPUT);
        String hash=auth.hash(token);
        if(previous!=null&&previous.tokenHash().equals(hash))return reject(Decision.TOKEN_REUSED);
        long expires;
        try{expires=Math.addExact(now,TerminalAuthenticationService.LIFETIME_MS);}catch(ArithmeticException ex){return reject(Decision.CLOCK_INVALID);}
        return new Plan(Decision.READY,intent,previous,now,version,expires,hash);
    }
}
