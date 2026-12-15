package jp.jobridge.attendance.repository;

import jp.jobridge.attendance.model.Terminal;

/** 将来の永続化契約のみ。SQL/Bean/実DB入口なし。
 * 職員PK→端末→guard の順（guard採用・正式DD06は別承認）で最新行を照合し、
 * 管理者権限/authVersion/有効セッション、処理権、信頼時刻、対象/versionを再検証。
 * 登録は端末+初期BLOCKED guard（正式採用後）+監査、更新/失効は期待version条件で
 * 端末+監査を原子保存。未解決guardを解除しない。token_hash UNIQUE、旧資格を再利用しない。
 * commit確認後のみ原文をCookieへ渡す。結果不明では再実行せず管理者照合。
 * 通常再起動/復元後の照合・停止保証は外部契約であり、ここでは実装しない。 */
public interface TerminalRepository {
    enum Operation { REGISTER, REISSUE, REVOKE }
    enum Outcome { COMMITTED, NOT_STARTED, ROLLED_BACK, UNKNOWN }
    /** 信頼済みサーバー側の認証・認可判定からのみ組み立てる。自己申告や権限証明ではない。 */
    record AdminSnapshot(long staffId,long authVersion,boolean authorized) {
        public AdminSnapshot {if(staffId<=0||authVersion<=0)throw new IllegalArgumentException("INVALID_ADMIN_SNAPSHOT");}
        @Override public String toString(){return "AdminSnapshot[REDACTED]";}
    }
    record Intent(Operation operation,long staffId,long authVersion,long terminalId,long expectedVersion,String terminalName) {
        public Intent {
            if(operation==null||staffId<=0||authVersion<=0||!Terminal.validName(terminalName)
                    ||(operation==Operation.REGISTER?(terminalId!=0||expectedVersion!=0):(terminalId<=0||expectedVersion<=0)))
                throw new IllegalArgumentException("INVALID_TERMINAL_INTENT");
        }
        public boolean authorizedBy(AdminSnapshot admin){return admin!=null&&admin.authorized()&&admin.staffId()==staffId&&admin.authVersion()==authVersion;}
        @Override public String toString(){return "TerminalIntent[REDACTED]";}
    }
    record WriteResult(Outcome outcome,Long terminalId,Long version) {
        public WriteResult {
            if(outcome==null||(outcome==Outcome.COMMITTED?(terminalId==null||terminalId<=0||version==null||version<=0):(terminalId!=null||version!=null)))
                throw new IllegalArgumentException("INVALID_TERMINAL_OUTCOME");
        }
        @Override public String toString(){return "TerminalWriteResult["+outcome+"]";}
    }
}
