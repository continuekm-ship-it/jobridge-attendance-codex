package jp.jobridge.attendance.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import jp.jobridge.attendance.repository.TerminalRepository.*;

/** 1打刻端末向け、一つの登録交換を保持するDB非依存部品。
 * 管理者主体/対象/versionに結合し、同一インスタンス内の原子的claimのみ保証。
 * 呼出元は一つの共有Store、最新管理者認可、信頼済み時計、別の耐障害照合を確立する。
 * 再起動で未使用コードは失効するが、結果不明を解消したとは扱わない。
 * このクラスを再生成して停止解除してはならない。原文は保存しない。 */
public final class TerminalRegistrationCodeStore {
    public static final long TTL_MS=600_000;
    private final QrTokenGenerator tokens=new QrTokenGenerator();
    private Entry entry;
    private long highWater=-1;
    private boolean closed;
    public enum Status { ISSUED, CLAIMED, DENIED, BUSY, INVALID_OR_EXPIRED, CLOSED, COMPLETED, NOT_COMMITTED, UNKNOWN }
    public record Issued(Status status,String code){@Override public String toString(){return "TerminalCodeIssued["+status+"]";}}
    public static final class Claim {
        private final Intent intent;
        private final long expires;
        private Claim(Intent intent,long expires){this.intent=intent;this.expires=expires;}
        public Intent intent(){return intent;}
        public long expiresAtEpochMs(){return expires;}
        @Override public String toString(){return "TerminalCodeClaim[REDACTED]";}
    }
    public record Claimed(Status status,Claim claim){@Override public String toString(){return "TerminalCodeClaimed["+status+"]";}}
    private static final class Entry {
        final Intent intent;final byte[] hash;final long expires;Claim claim;
        Entry(Intent intent,byte[] hash,long expires){this.intent=intent;this.hash=hash;this.expires=expires;}
    }
    private boolean observe(long now){
        if(closed)return false;
        if(now<0||now<highWater){closed=true;return false;}
        highWater=now;return true;
    }
    private static byte[] hash(String code){return QrTokenGenerator.sha256(("JOBRIDGE-TERMINAL-REGISTRATION-V1\0"+code).getBytes(StandardCharsets.US_ASCII));}
    private static Issued issued(Status s){return new Issued(s,null);}
    private static Claimed claimed(Status s){return new Claimed(s,null);}
    private void expire(long now){if(entry!=null&&entry.claim==null&&now>=entry.expires)entry=null;}
    public synchronized Issued issue(Intent intent,AdminSnapshot admin,long now){
        if(!observe(now))return issued(Status.CLOSED);
        if(intent==null||intent.operation()==Operation.REVOKE||!intent.authorizedBy(admin))return issued(Status.DENIED);
        expire(now);
        if(entry!=null)return issued(Status.BUSY);
        long expires;
        try{expires=Math.addExact(now,TTL_MS);}catch(ArithmeticException ex){closed=true;return issued(Status.CLOSED);}
        String code=tokens.generate();entry=new Entry(intent,hash(code),expires);
        return new Issued(Status.ISSUED,code);
    }
    public synchronized Claimed claim(String code,Intent intent,AdminSnapshot admin,long now){
        if(!observe(now))return claimed(Status.CLOSED);
        if(intent==null||!intent.authorizedBy(admin))return claimed(Status.DENIED);
        expire(now);
        if(entry==null||!tokens.validateFormat(code)||!entry.intent.equals(intent)||!MessageDigest.isEqual(entry.hash,hash(code)))return claimed(Status.INVALID_OR_EXPIRED);
        if(entry.claim!=null)return claimed(Status.BUSY);
        entry.claim=new Claim(intent,entry.expires);
        return new Claimed(Status.CLAIMED,entry.claim);
    }
    /** 保存直前の最新権限・期限照合。実DBロック下で再検証する契約は別途必要。 */
    public synchronized boolean validForWrite(Claim claim,AdminSnapshot admin,long now){
        if(!observe(now)||claim==null||entry==null||entry.claim!=claim||now>=claim.expires)return false;
        if(!claim.intent.authorizedBy(admin)){closed=true;return false;}
        return true;
    }
    /** 確定結果の通知だけ。失敗確定でも元コードを復活させない。 */
    public synchronized Status complete(Claim claim,WriteResult result){
        if(claim==null||entry==null||entry.claim!=claim)throw new IllegalStateException("INVALID_TERMINAL_CLAIM");
        Intent intent=entry.intent;entry=null;
        if(result==null||result.outcome()==Outcome.UNKNOWN){closed=true;return Status.UNKNOWN;}
        if(result.outcome()==Outcome.COMMITTED){
            if(intent.expectedVersion()==Long.MAX_VALUE||result.version()!=intent.expectedVersion()+1||intent.operation()!=Operation.REGISTER&&result.terminalId()!=intent.terminalId()){
                closed=true;return Status.UNKNOWN;
            }
            return Status.COMPLETED;
        }
        return Status.NOT_COMMITTED;
    }
    public synchronized Status markUnknown(Claim claim){return complete(claim,new WriteResult(Outcome.UNKNOWN,null,null));}
}
