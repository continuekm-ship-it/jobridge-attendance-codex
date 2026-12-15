package jp.jobridge.attendance.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import jp.jobridge.attendance.model.Terminal;

/** 資格の照合のみ。最新行・信頼時刻・外部停止状態・HTTP境界の確立は呼出元責務。
 * この結果は打刻・guard解除の許可ではない。利用者QR照合経路とは分離する。 */
public final class TerminalAuthenticationService {
    public static final long LIFETIME_MS=90L*24*60*60*1000;
    public static final long WARNING_MS=14L*24*60*60*1000;
    private final QrTokenGenerator tokens=new QrTokenGenerator();
    public enum Status { VALID, EXPIRING, INVALID, REVOKED, EXPIRED, CLOCK_OR_ROW_INVALID }
    public record Evaluation(Status status,long terminalId,long version) {
        public Evaluation {
            if(status==null||(status==Status.VALID||status==Status.EXPIRING?terminalId<=0||version<=0:terminalId!=0||version!=0))
                throw new IllegalArgumentException("INVALID_TERMINAL_EVALUATION");
        }
        @Override public String toString(){return "TerminalEvaluation["+status+"]";}
    }
    /** SHA-256、端末専用の用途分離。原文は保持しない。 */
    public String hash(String token){
        if(!tokens.validateFormat(token))throw new IllegalArgumentException("INVALID_TERMINAL_TOKEN");
        return java.util.HexFormat.of().formatHex(QrTokenGenerator.sha256(("JOBRIDGE-TERMINAL-TOKEN-V1\0"+token).getBytes(StandardCharsets.US_ASCII)));
    }
    public boolean validFormat(String token){return tokens.validateFormat(token);}
    private static Evaluation reject(Status s){return new Evaluation(s,0,0);}
    public Evaluation evaluate(Terminal row,String token,long now){
        if(row==null||!validFormat(token)||!MessageDigest.isEqual(row.tokenHash().getBytes(StandardCharsets.US_ASCII),hash(token).getBytes(StandardCharsets.US_ASCII)))return reject(Status.INVALID);
        if(now<row.issuedAtEpochMs()||row.expiresAtEpochMs()-row.issuedAtEpochMs()!=LIFETIME_MS
                ||row.revokedAtEpochMs()!=null&&now<row.revokedAtEpochMs())return reject(Status.CLOCK_OR_ROW_INVALID);
        if(!row.active())return reject(Status.REVOKED);
        if(now>=row.expiresAtEpochMs())return reject(Status.EXPIRED);
        return new Evaluation(row.expiresAtEpochMs()-now<=WARNING_MS?Status.EXPIRING:Status.VALID,row.id(),row.version());
    }
    /** 要求IDの資格世代との一致のみ。署名・期限・停止状態を代替しない。 */
    public boolean matchesGeneration(Evaluation e,long id,long version){return e!=null&&(e.status()==Status.VALID||e.status()==Status.EXPIRING)&&e.terminalId()==id&&e.version()==version;}
}
