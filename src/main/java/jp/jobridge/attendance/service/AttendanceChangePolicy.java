package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.model.Attendance.Source;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.AttendanceInputPolicy.*;

/** Pure planning; no repository or token authority. */
public final class AttendanceChangePolicy {
    public enum Operation { CREATE, CORRECT, DELETE, RESTORE }
    public enum Warning { SAME_TIME, HISTORY_UNKNOWN, NON_ACTIVE, OUTSIDE_ENROLLMENT, DELETED_EXISTS,
        CORRECTION, DELETE, RESTORE, PAST_SCHEDULE_LIMIT }
    public record Input(AttendanceType type,TimeEdit start,TimeEdit end,String contact,String note,
                        boolean correctSchedule,LocalTime plannedStart,LocalTime plannedEnd) {
        @Override public String toString(){return "AttendanceInput[REDACTED]";}
    }
    public record Command(Operation operation,long userId,LocalDate date,long targetId,long expectedVersion,Input input,String reason) {
        @Override public String toString(){return "AttendanceCommand[REDACTED]";}
    }
    /** Repository must provide a successful complete snapshot for this user/day, including all deleted rows. */
    public record Snapshot(User user,List<UserStatusHistory> histories,List<BaseSchedule> base,List<DailySchedule> daily,List<Attendance> rows) {
        public Snapshot {Objects.requireNonNull(user);histories=List.copyOf(histories);base=List.copyOf(base);daily=List.copyOf(daily);rows=List.copyOf(rows);}
        @Override public String toString(){return "AttendanceSnapshot[REDACTED]";}
    }
    public record Values(AttendanceType type,LocalTime start,LocalTime end,Source source,ActualPair actual,String contact,String note) {
        @Override public String toString(){return "AttendanceValues[REDACTED]";}
    }
    public record Premises(Command command,User user,List<Attendance> rows,AttendanceEligibilityPolicy.Evaluation eligibility,
                           ResolvedSchedule resolved,Values values,Set<Warning> warnings) {
        public Premises {rows=List.copyOf(rows);warnings=Set.copyOf(warnings);}
        @Override public String toString(){return "AttendancePremises[REDACTED]";}
    }
    public record Plan(Status status,Premises premises,Attendance before,long actorId,long operationMs,long nextVersion) {
        public boolean planned(){return premises!=null;}
        public Set<Warning> warnings(){return planned()?premises.warnings():Set.of();}
        public Attendance after(long persistedId){
            if(!planned()||persistedId<=0||(before!=null&&persistedId!=before.id()))throw new IllegalArgumentException("INVALID_PERSISTED_ID");
            if(before==null&&premises.rows().stream().anyMatch(a->a.id()==persistedId))throw new IllegalArgumentException("REUSED_ATTENDANCE_ID");
            if(status==Status.UNCHANGED)return before;
            var c=premises.command();var v=premises.values();boolean deleted=c.operation()==Operation.DELETE;
            return new Attendance(persistedId,c.userId(),c.date(),v.type(),v.start(),v.end(),v.source(),v.actual().start().epochSecond(),v.actual().end().epochSecond(),v.contact(),v.actual().start().method(),v.actual().end().method(),v.note(),
                    before==null?Long.valueOf(actorId):before.createdByStaffId(),actorId,before==null?null:before.terminalId(),deleted,
                    deleted?operationMs:null,deleted?actorId:null,nextVersion,before==null?operationMs:before.createdAtEpochMs(),operationMs);
        }
        @Override public String toString(){return "AttendancePlan["+status+"]";}
    }
    private final AttendanceInputPolicy input=new AttendanceInputPolicy();
    private final ScheduleResolver schedules=new ScheduleResolver();
    private final AttendanceEligibilityPolicy eligibility=new AttendanceEligibilityPolicy();
    public static Permission permission(Operation op){return switch(op){case CREATE->Permission.REGISTER_ATTENDANCE;case CORRECT->Permission.EDIT_ATTENDANCE;case DELETE->Permission.DELETE_ATTENDANCE;case RESTORE->Permission.RESTORE_ATTENDANCE;};}
    public static boolean allowed(StaffPrincipal actor,Permission p){return actor!=null&&actor.staffId()>0&&actor.authVersion()>0&&new AuthorizationPolicy().isAllowed(ActorType.STAFF,actor.role(),actor.mustChangePassword(),p);}
    public static boolean validCommand(Command c){return c!=null&&c.operation()!=null&&c.userId()>0&&c.date()!=null&&c.date().getYear()>=1000&&c.date().getYear()<=9999
        &&(c.operation()==Operation.CREATE ? c.targetId()==0&&c.expectedVersion()==0 : c.targetId()>0&&c.expectedVersion()>0)
        &&((c.operation()==Operation.CREATE||c.operation()==Operation.CORRECT)==(c.input()!=null));}
    private static Plan reject(Status s){return new Plan(s,null,null,0,0,0);}
    private static Values values(Attendance a){return new Values(a.attendanceType(),a.scheduledStartTime(),a.scheduledEndTime(),a.scheduleSource(),
        new ActualPair(new Actual(a.actualStartAtEpochS(),a.startMethod()),new Actual(a.actualEndAtEpochS(),a.endMethod())),a.contactStatus(),a.note());}
    private static Actual createActual(AttendanceInputPolicy p,LocalDate d,TimeEdit e){if(e==null||e.mode()==EditMode.KEEP||(e.mode()!=EditMode.REMOVE&&(e.value()==null||e.value().isEmpty())))throw new IllegalArgumentException("INVALID_CREATE_EDIT");return p.manualActual(d,e.value(),e.mode()==EditMode.SECOND);}
    public Plan plan(StaffPrincipal actor,Command c,Snapshot snapshot,Instant now){
        if(!validCommand(c))return reject(Status.INPUT_INVALID);
        if(!allowed(actor,permission(c.operation())))return reject(Status.DENIED);
        if(now==null)return reject(Status.CLOCK_INVALID);
        try {
            LocalDate today=now.atZone(ZoneId.of("Asia/Tokyo")).toLocalDate();long ms=now.toEpochMilli();
            if(c.date().isAfter(today))return reject(Status.INPUT_INVALID);
            input.validateText(c.reason());
            if(snapshot==null||snapshot.user().id()!=c.userId())return reject(Status.INTERNAL_ERROR);
            var rows=new ArrayList<>(snapshot.rows());rows.sort(Comparator.comparingLong(Attendance::id));
            Set<Long> ids=new HashSet<>();Attendance before=null,active=null;
            for(var a:rows){if(!ids.add(a.id())||a.userId()!=c.userId()||!a.attendanceDate().equals(c.date()))return reject(Status.INTERNAL_ERROR);
                if(!a.isDeleted()){if(active!=null)return reject(Status.INTERNAL_ERROR);active=a;}
                if(a.id()==c.targetId())before=a;}
            if(c.operation()==Operation.CREATE){if(active!=null)return reject(Status.ACTIVE_EXISTS);}
            else{if(before==null)return reject(Status.NOT_FOUND);if(before.version()!=c.expectedVersion())return reject(Status.VERSION_CONFLICT);
                if(ms<before.updatedAtEpochMs())return reject(Status.CLOCK_INVALID);
                if(c.operation()==Operation.RESTORE){if(!before.isDeleted())return reject(Status.INVALID_STATE);if(active!=null)return reject(Status.ACTIVE_EXISTS);}
                else if(before.isDeleted())return reject(Status.INVALID_STATE);}
            var warnings=EnumSet.noneOf(Warning.class);AttendanceEligibilityPolicy.Evaluation eval=null;ResolvedSchedule resolved=null;Values v;
            if(c.operation()==Operation.CREATE||c.operation()==Operation.CORRECT){
                eval=eligibility.evaluateManual(c.userId(),true,c.date(),today,c.operation()==Operation.CREATE?AttendanceEligibilityPolicy.Operation.MANUAL_CREATE:AttendanceEligibilityPolicy.Operation.MANUAL_CORRECT,snapshot.histories());
                if(eval.decision()==AttendanceEligibilityPolicy.Decision.REJECTED)return reject(Status.INPUT_INVALID);
                for(var reason:eval.reasons())switch(reason){case HISTORY_UNKNOWN->warnings.add(Warning.HISTORY_UNKNOWN);case NON_ACTIVE->warnings.add(Warning.NON_ACTIVE);case OUTSIDE_ENROLLMENT->warnings.add(Warning.OUTSIDE_ENROLLMENT);default->throw new IllegalArgumentException("INVALID_ELIGIBILITY");}
                Input i=c.input();ActualPair pair;LocalTime ps,pe;Source source;
                if(c.operation()==Operation.CREATE){
                    if(i.correctSchedule()||i.plannedStart()!=null||i.plannedEnd()!=null)return reject(Status.INPUT_INVALID);
                    pair=new ActualPair(createActual(input,c.date(),i.start()),createActual(input,c.date(),i.end()));
                    resolved=schedules.resolve(c.userId(),c.date(),snapshot.base(),snapshot.daily());ps=resolved.startTime();pe=resolved.endTime();source=Source.valueOf(resolved.source().name());
                    if(!rows.isEmpty())warnings.add(Warning.DELETED_EXISTS);
                    if(c.date().isBefore(today))warnings.add(Warning.PAST_SCHEDULE_LIMIT);
                }else{
                    warnings.add(Warning.CORRECTION);var old=values(before);
                    pair=input.deriveCorrection(c.date(),old.type(),old.actual(),i.type(),i.start(),i.end());
                    if(!i.correctSchedule()&&(i.plannedStart()!=null||i.plannedEnd()!=null))return reject(Status.INPUT_INVALID);
                    ps=i.correctSchedule()?i.plannedStart():old.start();pe=i.correctSchedule()?i.plannedEnd():old.end();source=i.correctSchedule()?Source.CORRECTION:old.source();
                }
                if(input.validate(c.date(),i.type(),pair,i.contact(),i.note(),c.reason(),now.getEpochSecond(),false)==AttendanceInputPolicy.Result.WARNING_SAME_TIME)warnings.add(Warning.SAME_TIME);
                new AttendanceCalculator().calculate(i.type(),c.date(),ps,pe,pair.start().epochSecond(),pair.end().epochSecond());
                v=new Values(i.type(),ps,pe,source,pair,i.contact(),i.note());
            }else{v=values(before);warnings.add(c.operation()==Operation.DELETE?Warning.DELETE:Warning.RESTORE);}
            Status result=switch(c.operation()){case CREATE->Status.CREATED;case CORRECT->v.equals(values(before))?Status.UNCHANGED:Status.CORRECTED;case DELETE->Status.DELETED;case RESTORE->Status.RESTORED;};
            long version=before==null?1:result==Status.UNCHANGED?before.version():Math.addExact(before.version(),1);
            return new Plan(result,new Premises(c,snapshot.user(),rows,eval,resolved,v,warnings),before,actor.staffId(),ms,version);
        }catch(IllegalArgumentException e){return reject(Status.INPUT_INVALID);}catch(RuntimeException e){return reject(Status.INTERNAL_ERROR);}
    }
}
