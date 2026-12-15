package jp.jobridge.attendance.repository;

/** 将来の永続化契約。実装・接続・書込入口はこの段階では設けない。
 * 職員認証/権限・authVersionを職員ロック下で再検証し、利用者行→資格行を最新読取。
 * 共通利用者ロック下で計画を再生成し、旧資格の無効化、新規hash、監査を同一TXで保存。
 * 発行・再発行は一人一有効資格の制約を維持。生成列への書込なし。
 * 結果不明時は再実行せず照合。原文の配布は確実なcommit確認後のみ。 */
public interface QrCredentialRepository {
    enum Operation { ISSUE, REISSUE, REVOKE }
    enum Outcome { COMMITTED, NOT_STARTED, ROLLED_BACK, UNKNOWN }
    record Active(long id,long userId,String tokenHash,long issuedAtEpochMs) {
        public Active {
            if(id<=0||userId<=0||!isHash(tokenHash)||issuedAtEpochMs<0)
                throw new IllegalArgumentException("INVALID_QR_CREDENTIAL");
        }
        @Override public String toString(){return "QrCredential[REDACTED]";}
    }
    static boolean isHash(String hash){return hash!=null&&hash.matches("[0-9a-f]{64}");}
    /** 確定結果の参照ID。UNKNOWNには成功IDを含めない。 */
    record WriteResult(Outcome outcome,Long credentialId) {
        public WriteResult {
            if(outcome==null||(outcome==Outcome.COMMITTED)!=(credentialId!=null)
                    ||credentialId!=null&&credentialId<=0) throw new IllegalArgumentException("INVALID_CREDENTIAL_OUTCOME");
        }
        @Override public String toString(){return "QrCredentialWriteResult["+outcome+"]";}
    }
}
