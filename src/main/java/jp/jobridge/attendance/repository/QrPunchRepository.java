package jp.jobridge.attendance.repository;

import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.service.QrPunchService;
import jp.jobridge.attendance.service.QrRequestIdService;

/** 将来のTX-B保存契約のみ。SQL/実行入口なし。TX-A/A'のcommit済み予約・短寿命単回実行権を
 * 必須とし、端末→guard→既存要求→利用者→資格/scan→予定/勤怠→履歴/ログ/新要求の順に
 * ロック・最新読取。認証、署名、fingerprint、信頼時刻、30秒期限、世代、実行権を再検証。
 * 計画はその場で再生成。成功は勤怠・scan・確定要求・端末監査・RESULT_READYを同一TX。
 * 確定業務拒否は勤怠/scan不変、結果・監査・RESULT_READYのみ。同一要求の結果は不変。
 * 不明時は再実行せず、読取専用照会（自動最大1回）。ACK・復旧は別TX。 */
public interface QrPunchRepository {
    enum Outcome { COMMITTED, NOT_STARTED, ROLLED_BACK, UNKNOWN }
    /** 予約照合の値であり、これだけで実行権は成立しない。 */
    record Fence(long terminalId,long terminalVersion,long processingGuardVersion,String requestId,String fingerprint){
        public Fence {
            if(terminalId<=0||terminalVersion<=0||processingGuardVersion<=0||processingGuardVersion==Long.MAX_VALUE
                    ||!new QrRequestIdService().validateFormat(requestId)||!QrCredentialRepository.isHash(fingerprint))
                throw new IllegalArgumentException("INVALID_QR_FENCE");
        }
        @Override public String toString(){return "QrFence[REDACTED]";}
    }
    /** 保存候補。scanAfter=nullは更新なしであり、scan削除を意味しない。 */
    record Bundle(Fence fence,QrPunchService.Plan plan,Attendance saved,QrPunchResult result,Long scanAfterEpochMs,long resultGuardVersion){
        public Bundle {
            if(fence==null||plan==null||result==null||plan.state()==QrPunchService.State.STOP
                    ||fence.terminalId()!=plan.terminalId()||resultGuardVersion!=fence.processingGuardVersion()+1
                    ||!plan.resultCandidate(saved).equals(result)
                    ||(plan.state()==QrPunchService.State.PLAN ? saved==null||scanAfterEpochMs==null||scanAfterEpochMs!=plan.operationEpochMs()
                        : saved!=null||scanAfterEpochMs!=null)) throw new IllegalArgumentException("INVALID_QR_BUNDLE");
        }
        @Override public String toString(){return "QrBundle[REDACTED]";}
    }
    /** TX結果不明は確定失敗/確定結果と区別し、結果や新規実行許可を持たない。 */
    record WriteResult(Outcome outcome,QrPunchResult finalResult){
        public WriteResult {
            if(outcome==null||(outcome==Outcome.COMMITTED)!=(finalResult!=null))throw new IllegalArgumentException("INVALID_QR_WRITE_OUTCOME");
        }
        @Override public String toString(){return "QrWriteResult["+outcome+"]";}
    }
    enum LookupState { FOUND, NOT_FOUND, MISMATCH, DENIED, UNAVAILABLE }
    /** 署名・期限・認証・指紋を照合した読取専用結果契約。NOT_FOUNDでも新規実行しない。 */
    record LookupResult(LookupState state,QrPunchResult finalResult){
        public LookupResult {
            if(state==null||(state==LookupState.FOUND)!=(finalResult!=null))throw new IllegalArgumentException("INVALID_QR_LOOKUP");
        }
        @Override public String toString(){return "QrLookupResult["+state+"]";}
    }
}
