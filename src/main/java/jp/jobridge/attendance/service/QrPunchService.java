package jp.jobridge.attendance.service;

import java.time.*;
import java.util.List;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.dto.QrPunchResult.Code;
import jp.jobridge.attendance.dto.QrPunchResult.Type;
import jp.jobridge.attendance.service.QrPunchPolicy.Decision;

/** QR-TX-B内で再評価するための純粋な勤怠更新計画。認証・資格・署名・clock・予約・実行権・
 * guard/version・既処理要求照合は呼出元の必須条件。今回は実行入口なし。 */
public final class QrPunchService {
    private final QrPunchPolicy policy=new QrPunchPolicy();
    public enum State { PLAN, BUSINESS_REJECT, STOP }
    /** 既存ScheduleResolverの解決結果を後続の接続層が投影。退所時は参照しない。 */
    public record Schedule(long userId,LocalDate date,LocalTime start,LocalTime end,Attendance.Source source) {
        public Schedule {
            if(userId<=0||date==null||source==null||source==Attendance.Source.CORRECTION
                    ||source==Attendance.Source.UNSET&&(start!=null||end!=null)) throw new IllegalArgumentException("INVALID_QR_SCHEDULE");
        }
    }
    public static final class Plan {
        private final State state; private final Decision decision; private final User user; private final Attendance before;
        private final long terminalId,now; private final Long lastSuccess; private final Schedule schedule;
        private Plan(State state,Decision decision,User user,Attendance before,long terminalId,long now,Long lastSuccess,Schedule schedule){
            this.state=state;this.decision=decision;this.user=user;this.before=before;this.terminalId=terminalId;this.now=now;this.lastSuccess=lastSuccess;this.schedule=schedule;
        }
        public State state(){return state;} public Decision decision(){return decision;}
        public Attendance before(){return before;} public long terminalId(){return terminalId;} public long operationEpochMs(){return now;}
        public Long expectedLastSuccessEpochMs(){return lastSuccess;}
        public long userId(){return user==null?0:user.id();} public long userVersion(){return user==null?0:user.version();}
        /** generatedIdはINSERTの実ID。UPDATEは既存IDのみ。DB生成列なし。 */
        public Attendance after(long id){
            if(state!=State.PLAN||id<=0)throw new IllegalStateException("NO_QR_UPDATE_PLAN");
            if(before==null) return new Attendance(id,user.id(),schedule.date(),AttendanceType.ONSITE,schedule.start(),schedule.end(),schedule.source(),
                    now/1000,null,null,RegistrationMethod.QR,null,null,null,null,terminalId,false,null,null,1,now,now);
            if(id!=before.id())throw new IllegalArgumentException("QR_ATTENDANCE_ID_MISMATCH");
            return new Attendance(id,before.userId(),before.attendanceDate(),before.attendanceType(),before.scheduledStartTime(),before.scheduledEndTime(),before.scheduleSource(),
                    before.actualStartAtEpochS(),now/1000,before.contactStatus(),before.startMethod(),RegistrationMethod.QR,before.note(),before.createdByStaffId(),null,terminalId,
                    false,null,null,Math.addExact(before.version(),1),before.createdAtEpochMs(),now);
        }
        /** 保存候補値。確定通知はこのメソッドでは行わない。 */
        public QrPunchResult resultCandidate(Attendance saved){
            if(state==State.STOP)throw new IllegalStateException("QR_STOP_HAS_NO_FINAL_RESULT");
            if(state==State.BUSINESS_REJECT){
                if(saved!=null)throw new IllegalArgumentException("REJECT_WITH_ATTENDANCE_UPDATE");
                if(user==null)return QrPunchResult.reject(Code.INVALID_QR,null); // unknown or revoked QR: no user is disclosed
                return QrPunchResult.reject(Code.valueOf(decision.name()),user.id());
            }
            if(saved==null||!after(saved.id()).equals(saved))throw new IllegalArgumentException("QR_SAVED_ROW_MISMATCH");
            return new QrPunchResult(Code.SUCCESS,before==null?Type.CHECK_IN:Type.CHECK_OUT,user.id(),saved.id(),now/1000,user.name());
        }
        @Override public String toString(){return "QrPunchPlan["+state+","+decision+"]";}
    }
    /** Unknown or revoked QR: a stored INVALID_QR rejection without any user, attendance or scan-state change. */
    public Plan invalidQr(long terminalId,long now){
        if(terminalId<=0||now<0)return stop(Decision.INVALID_SNAPSHOT);
        return new Plan(State.BUSINESS_REJECT,null,null,null,terminalId,now,null,null);
    }
    private static Plan stop(Decision d){return new Plan(State.STOP,d,null,null,0,0,null,null);}
    public Plan plan(User user,long terminalId,long now,Long lastSuccess,List<Attendance> rows,Schedule schedule){
        if(terminalId<=0||user==null||user.name().isBlank()||rows==null||now<user.updatedAtEpochMs())return stop(Decision.INVALID_SNAPSHOT);
        try {rows=List.copyOf(rows);} catch(NullPointerException ex){return stop(Decision.INVALID_SNAPSHOT);}
        Decision d=policy.evaluate(user,now,lastSuccess,rows);
        if(d==Decision.INVALID_SNAPSHOT||d==Decision.CLOCK_REVERSED||d==Decision.INVALID_ACTUAL_TIME)return stop(d);
        if(d!=Decision.CHECK_IN&&d!=Decision.CHECK_OUT)return new Plan(State.BUSINESS_REJECT,d,user,null,terminalId,now,lastSuccess,null);
        Attendance before=null;
        if(d==Decision.CHECK_OUT){
            before=rows.stream().filter(a->!a.isDeleted()).findFirst().orElseThrow();
            if(before.version()==Long.MAX_VALUE||now<before.updatedAtEpochMs())return stop(Decision.INVALID_SNAPSHOT);
        }else if(schedule==null||schedule.userId()!=user.id()||!schedule.date().equals(policy.targetDate(now)))return stop(Decision.INVALID_SNAPSHOT);
        Plan plan=new Plan(State.PLAN,d,user,before,terminalId,now,lastSuccess,d==Decision.CHECK_IN?schedule:null);
        try {plan.after(before==null?1:before.id());} catch(IllegalArgumentException|ArithmeticException ex){return stop(Decision.INVALID_SNAPSHOT);}
        return plan;
    }
}
