package jp.jobridge.attendance.service.operations;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository.*;
import static jp.jobridge.attendance.repository.operations.OperationsReadRepository.JST;
import static jp.jobridge.attendance.repository.operations.OperationsReadRepository.LIMIT;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.Assessment;

/** DB-free service. No scheduling/dump/restore/delete, no fallback data, no concrete bean. */
public final class OperationsService {
    public enum Status { READY, DENIED, INVALID, UNAVAILABLE, CONFLICT, ROLLED_BACK, UNKNOWN }
    public record Result<T>(Status status,T data) {
        public Result {
            if(status==null || (status==Status.READY)!=(data!=null))
                throw new IllegalArgumentException("INVALID_OPERATIONS_RESULT");
        }
        @Override public String toString(){return "OperationsResult["+status+"]";}
    }
    public record SettingView(boolean soundEnabled,long version,boolean changeAvailable) {}
    public record AuditView(AuditQuery query,List<AuditRow> rows,boolean more) {
        public AuditView{rows=List.copyOf(rows);}
        @Override public String toString(){return "AuditView[REDACTED]";}
    }
    public record BackupView(List<BackupRow> rows,boolean more,boolean normalCandidate,
                             boolean stateVerified,Instant verifiedRecoveryPoint,Assessment currentRecoveryAge,Assessment rto) {
        public BackupView{rows=List.copyOf(rows);}
        public String recoveryPointJst(){return verifiedRecoveryPoint==null?"未確認":OperationsReadRepository.displayJst(verifiedRecoveryPoint);}
        @Override public String toString(){return "BackupView[REDACTED]";}
    }
    private final OperationsReadRepository read;
    private final SettingsService settings;
    private final boolean writerAvailable;
    private final SessionService sessions;
    private final Clock clock;
    public OperationsService(OperationsReadRepository read,SettingsRepository write,SessionService sessions,Clock clock){
        this.read=read; this.settings=new SettingsService(write);this.writerAvailable=write!=null;
        this.sessions=Objects.requireNonNull(sessions);this.clock=Objects.requireNonNull(clock);
    }
    public boolean readAvailable(){return read!=null;}
    public static boolean permitted(StaffPrincipal actor,Permission permission){
        return actor!=null && actor.staffId()>0 && actor.authVersion()>0 && new AuthorizationPolicy().isAllowed(
                ActorType.STAFF,actor.role(),actor.mustChangePassword(),permission);
    }
    private boolean authorized(SessionService.Handle handle,StaffPrincipal actor,Permission permission){
        return permitted(actor,permission)&&sessions.validate(handle,actor,false)!=null;
    }
    private static <T> Result<T> fail(Status status){return new Result<>(status,null);}
    private static Status mapped(State state){return state==State.DENIED?Status.DENIED:Status.UNAVAILABLE;}
    private static boolean time(Instant t){return t!=null&&!t.isBefore(Instant.EPOCH);}
    private static boolean ordered(Instant before,Instant at){return time(before)&&time(at)&&!at.isBefore(before);}
    private static boolean trusted(Instant t,Instant requested,Instant observed){
        return ordered(requested,t)&&ordered(t,observed);
    }
    private boolean stillAuthorized(SessionService.Handle h,StaffPrincipal a,Permission p){return authorized(h,a,p);}
    private Result<Setting> readSetting(SessionService.Handle h,StaffPrincipal a){
        Permission p=Permission.MANAGE_SETTINGS;
        if(!authorized(h,a,p))return fail(Status.DENIED);
        if(read==null)return fail(Status.UNAVAILABLE);
        Instant requested=clock.instant();if(!time(requested))return fail(Status.UNAVAILABLE);
        try{
            var got=read.settings(a,requested);
            if(!stillAuthorized(h,a,p))return fail(Status.DENIED);
            Instant observed=clock.instant();if(!ordered(requested,observed)||got==null)return fail(Status.UNAVAILABLE);
            if(got.state()!=State.READY)return fail(mapped(got.state()));
            var value=got.data();
            if(value.version()<=0 || (value.trustedAt()!=null&&!trusted(value.trustedAt(),requested,observed)))
                return fail(Status.UNAVAILABLE);
            return new Result<>(Status.READY,value);
        }catch(RuntimeException failure){return fail(Status.UNAVAILABLE);}
    }
    public Result<SettingView> getSettings(SessionService.Handle h,StaffPrincipal a){
        var result=readSetting(h,a);if(result.status()!=Status.READY)return fail(result.status());
        var value=result.data();
        return new Result<>(Status.READY,new SettingView(value.soundEnabled(),value.version(),
                writerAvailable&&value.trustedAt()!=null&&value.version()<Long.MAX_VALUE));
    }
    public Status changeSetting(SessionService.Handle h,StaffPrincipal a,String key,String value,long version){
        if(!authorized(h,a,Permission.MANAGE_SETTINGS))return Status.DENIED;
        if(SettingsPolicy.validate(key,value,version)!=SettingsPolicy.Input.VALID)return Status.INVALID;
        if(!writerAvailable)return Status.UNAVAILABLE;
        var snapshot=readSetting(h,a);
        if(snapshot.status()!=Status.READY)return snapshot.status();
        if(snapshot.data().version()!=version)return Status.CONFLICT;
        if(snapshot.data().trustedAt()==null)return Status.UNAVAILABLE;
        if(!authorized(h,a,Permission.MANAGE_SETTINGS))return Status.DENIED;
        if(!ordered(snapshot.data().trustedAt(),clock.instant()))return Status.UNAVAILABLE;
        // Existing CORE01 handles exact value, transaction contract, unknown result and no retry.
        var outcome=settings.change(a,key,value,version,snapshot.data().trustedAt());
        // Revoked session must not reveal the outcome. Never retry a potentially committed write.
        if(!authorized(h,a,Permission.MANAGE_SETTINGS))return Status.DENIED;
        return switch(outcome){
            case CONFIRMED->Status.READY;case DENIED->Status.DENIED;case INVALID->Status.INVALID;
            case UNAVAILABLE->Status.UNAVAILABLE;case CONFLICT->Status.CONFLICT;
            case ROLLED_BACK->Status.ROLLED_BACK;case UNKNOWN->Status.UNKNOWN;
        };
    }
    public Result<AuditView> audit(SessionService.Handle h,StaffPrincipal a,AuditQuery query){
        Permission p=Permission.VIEW_OPERATION_LOGS;
        if(!authorized(h,a,p))return fail(Status.DENIED);
        if(query==null)return fail(Status.INVALID);
        if(read==null)return fail(Status.UNAVAILABLE);
        try{
            Instant requested=clock.instant();if(!time(requested))return fail(Status.UNAVAILABLE);
            if(query.through().isAfter(LocalDate.ofInstant(requested,JST)))return fail(Status.INVALID);
            var got=read.audit(a,query,requested);
            if(!stillAuthorized(h,a,p))return fail(Status.DENIED);
            Instant observed=clock.instant();if(!ordered(requested,observed)||got==null)return fail(Status.UNAVAILABLE);
            if(got.state()!=State.READY)return fail(mapped(got.state()));
            var page=got.data();if(!validAudit(page,query,observed))return fail(Status.UNAVAILABLE);
            return new Result<>(Status.READY,new AuditView(query,page.rows(),page.more()));
        }catch(RuntimeException failure){return fail(Status.UNAVAILABLE);}
    }
    private static boolean validAudit(AuditPage page,AuditQuery q,Instant observed){
        if(page.rows().size()>LIMIT || (page.more()&&page.rows().size()!=LIMIT))return false;
        AuditRow prev=null;var ids=new HashSet<Long>();
        for(var row:page.rows()){
            if(row==null||row.id()<=0||!ids.add(row.id())||!ordered(row.at(),observed)
                    ||row.actor()==null||row.kind()==null||row.result()==null
                    ||(row.targetId()!=null&&row.targetId()<=0))return false;
            LocalDate d=LocalDate.ofInstant(row.at(),JST);
            if(d.isBefore(q.from())||d.isAfter(q.through())||(q.kind()!=null&&q.kind()!=row.kind())
                    ||(q.result()!=null&&q.result()!=row.result()))return false;
            if(prev!=null&&(row.at().isAfter(prev.at())||row.at().equals(prev.at())&&row.id()>=prev.id()))return false;
            prev=row;
        }
        return true;
    }
    public Result<BackupView> backups(SessionService.Handle h,StaffPrincipal a){
        Permission p=Permission.VIEW_BACKUPS;
        if(!authorized(h,a,p))return fail(Status.DENIED);
        if(read==null)return fail(Status.UNAVAILABLE);
        try{
            Instant requested=clock.instant();if(!time(requested))return fail(Status.UNAVAILABLE);
            var got=read.backups(a,requested);
            if(!stillAuthorized(h,a,p))return fail(Status.DENIED);
            Instant observed=clock.instant();if(!ordered(requested,observed)||got==null)return fail(Status.UNAVAILABLE);
            if(got.state()!=State.READY)return fail(mapped(got.state()));
            var page=got.data();if(!validBackups(page,observed))return fail(Status.UNAVAILABLE);
            boolean verified=page.startup()!=null&&page.startup().verifiedExternalState()&&page.startup().state()!=null;
            boolean trusted=page.trustedMeasurement()&&verified&&page.startup().trustedClock();
            // Current age is a warning candidate; actual RPO requires incident recovery-point evidence.
            Assessment age=RecoverySafetyPolicy.rpo(observed,page.verifiedRecoveryPoint(),trusted);
            Assessment rto=RecoverySafetyPolicy.rto(page.incidentAt(),page.safeResumeAt(),trusted
                    &&ordered(page.safeResumeAt(),observed));
            return new Result<>(Status.READY,new BackupView(page.rows(),page.more(),
                    RecoverySafetyPolicy.normalOperationCandidate(page.startup()),verified,
                    trusted&&ordered(page.verifiedRecoveryPoint(),observed)?page.verifiedRecoveryPoint():null,age,rto));
        }catch(RuntimeException failure){return fail(Status.UNAVAILABLE);}
    }
    private static boolean validBackups(BackupPage page,Instant observed){
        if(page.rows().size()>LIMIT||(page.more()&&page.rows().size()!=LIMIT))return false;
        BackupRow prev=null;var ids=new HashSet<Long>();
        for(var row:page.rows()){
            if(row==null||row.id()<=0||!ids.add(row.id())||row.mode()==null||row.result()==null
                    ||!ordered(row.startedAt(),observed)
                    ||(row.mode()==Mode.AUTO?row.staffId()!=null:row.staffId()==null||row.staffId()<=0)
                    ||(row.finishedAt()!=null&&(!ordered(row.startedAt(),row.finishedAt())||!ordered(row.finishedAt(),observed)))
                    ||(row.result()==HistoryResult.RUNNING&&row.finishedAt()!=null)
                    ||((row.result()==HistoryResult.SUCCESS||row.result()==HistoryResult.FAILURE)&&row.finishedAt()==null)
                    ||(row.storageVerified()&&row.result()!=HistoryResult.SUCCESS)
                    ||(row.restoreVerified()&&!row.storageVerified()))return false;
            if(prev!=null&&(row.startedAt().isAfter(prev.startedAt())||
                    row.startedAt().equals(prev.startedAt())&&row.id()>=prev.id()))return false;
            prev=row;
        }
        return true;
    }
    /** Intentionally closed until real persistent admission and execution adapter is approved.
     * No process guard is treated as durable admission and there is no execution entry point. */
    public Status manualBackup(SessionService.Handle h,StaffPrincipal a){
        return authorized(h,a,Permission.MANUAL_BACKUP)?Status.UNAVAILABLE:Status.DENIED;
    }
}
