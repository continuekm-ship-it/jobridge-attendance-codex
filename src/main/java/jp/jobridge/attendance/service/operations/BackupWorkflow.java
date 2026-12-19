package jp.jobridge.attendance.service.operations;

import java.time.*;
import jp.jobridge.attendance.repository.operations.BackupWorkflowPort;
import jp.jobridge.attendance.repository.operations.BackupWorkflowPort.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.operations.BackupExecutionGuard.Request;
import jp.jobridge.attendance.service.operations.BackupExecutionGuard.ExternalState;
import jp.jobridge.attendance.service.operations.BackupExecutionGuard.Completion;
import static jp.jobridge.attendance.service.operations.BackupVerificationPolicy.*;

/** DB-free orchestration candidate. No component registration, endpoint, scheduler,
 * real adapter, process launch, filesystem or secret operations. Results are evidence
 * candidates only; durable admission/reconciliation is an external contract. */
public final class BackupWorkflow {
    public enum Status { STORAGE_VERIFIED_CANDIDATE, CONFIRMED_FAILURE, DENIED, BUSY, NOT_DUE, UNAVAILABLE, RECONCILIATION_REQUIRED }
    public record Result(Status status,Long backupId) {
        @Override public String toString(){return "BackupWorkflowResult["+status+"]";}
    }
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private final BackupWorkflowPort port;
    private final SessionService sessions;
    private final Clock clock;
    private final BackupExecutionGuard guard=new BackupExecutionGuard();
    public BackupWorkflow(BackupWorkflowPort port,SessionService sessions,Clock clock){
        this.port=port;this.sessions=sessions;this.clock=clock;
    }
    public boolean requiresReconciliation(){return guard.requiresReconciliation();}
    public Result manual(SessionService.Handle h,StaffPrincipal a){return execute(Request.MANUAL,h,a,null);}
    /** Internal candidate only; no scheduler. A missed day is not replayed.
     * A current-day catch-up may be admitted once by the authoritative port. */
    public Result automatic(LocalDate dueDay){return execute(Request.AUTO,null,null,dueDay);}
    private boolean allowed(Request mode,SessionService.Handle h,StaffPrincipal a){
        if(mode==Request.AUTO)return a==null;
        try {
            if(sessions==null||h==null||!OperationsService.permitted(a,Permission.MANUAL_BACKUP))return false;
            var snapshot=sessions.validate(h,a,false);
            return snapshot!=null&&!snapshot.mustChangePassword();
        }catch(RuntimeException failure){return false;}
    }
    private static Result result(Status status){return new Result(status,null);}
    private Instant now(){
        try {
            Instant t=clock==null?null:clock.instant();
            return t!=null&&!t.isBefore(Instant.EPOCH)&&LocalDate.ofInstant(t,JST).getYear()<=9999?t:null;
        }catch(RuntimeException ex){return null;}
    }
    private static boolean ordered(Instant a,Instant b){return a!=null&&b!=null&&!a.isBefore(Instant.EPOCH)&&!b.isBefore(a);}
    private static boolean bounded(Instant start,Instant value,Instant end){return ordered(start,value)&&ordered(value,end);}
    private static boolean opaque(String s){return s!=null&&s.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");}
    private static boolean hash(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static boolean valid(Target t){
        return t!=null&&("MariaDB".equals(t.product())||"MySQL".equals(t.product()))
                &&opaque(t.version())&&opaque(t.schema())&&hash(t.jarHash())&&hash(t.configurationHash())
                &&opaque(t.formatId())&&opaque(t.keyId());
    }
    private static boolean matches(Target t,Identity i,long id,Instant start,Instant end){
        return valid(t)&&i!=null&&i.backupId()==id&&bounded(start,i.acquiredAt(),end)
                &&t.product().equals(i.dbProduct())&&t.version().equals(i.dbVersion())
                &&t.schema().equals(i.schemaVersion())&&t.jarHash().equals(i.jarSha256())
                &&t.configurationHash().equals(i.configurationSha256())&&t.formatId().equals(i.formatId())
                &&t.keyId().equals(i.keyId());
    }
    /** Forecast check with reconciliation explicitly assumed ONLY to decide whether
     * to request finalization. No storage verification result is returned here. */
    private static boolean mayRequestSuccess(Capture c,Admission admission,Instant seen){
        return c!=null&&c.state()==CaptureState.COMPLETE&&c.originalsPreserved()&&c.noUnresolvedArtifacts()
                &&matches(admission.target(),c.expected(),admission.backupId(),admission.startedAt(),seen)
                &&verify(c.expected(),c.observed(),c.expectedStorage(),c.observedStorage(),
                evidence(c,true))==BackupVerificationPolicy.Decision.MATCHED_STORAGE_EVIDENCE;
    }
    private static Evidence evidence(Capture c,boolean historyReconciled){
        return new Evidence(c.dumpCompleted(),c.authenticatedInner(),c.trustedOuter(),
                historyReconciled,c.atomicFileConfirmed(),c.noPlaintext());
    }
    private static boolean definitiveFailure(Capture c){
        return c!=null&&c.state()==CaptureState.FAILED&&c.originalsPreserved()&&c.noPlaintext()
                &&c.noUnresolvedArtifacts()&&!c.atomicFileConfirmed();
    }
    private static boolean validReceipt(Receipt r,Admission a,FinishKind k,Capture c){
        return r!=null&&r.backupId()==a.backupId()&&r.outcome()==k&&r.historyCommitted()
                &&OperationAuditPolicy.recorded(r.audit())
                &&(k==FinishKind.SUCCESS?c.expected().equals(r.identity())&&c.expectedStorage().equals(r.storage())
                   :r.identity()==null&&r.storage()==null);
    }
    private static OperationAuditPolicy.Event event(RequestContext request,FinishKind outcome,Instant at){
        var actor=request.mode()==Request.AUTO?new OperationAuditPolicy.Actor(OperationAuditPolicy.Subject.SYSTEM,null):
                new OperationAuditPolicy.Actor(OperationAuditPolicy.Subject.STAFF,request.actor().staffId());
        return new OperationAuditPolicy.Event(actor,
                request.mode()==Request.AUTO?OperationAuditPolicy.Operation.BACKUP_AUTO:OperationAuditPolicy.Operation.BACKUP_MANUAL,
                outcome==FinishKind.SUCCESS?OperationAuditPolicy.Result.SUCCESS:OperationAuditPolicy.Result.FAILURE,
                outcome==FinishKind.SUCCESS?OperationAuditPolicy.Reason.NONE:OperationAuditPolicy.Reason.UNAVAILABLE,at);
    }
    private Result block(Request mode,StaffPrincipal a){
        var d=guard.begin(mode,a,ExternalState.UNKNOWN);
        return result(d.decision()==BackupExecutionGuard.Decision.BUSY?Status.BUSY:Status.RECONCILIATION_REQUIRED);
    }
    private Result execute(Request mode,SessionService.Handle h,StaffPrincipal a,LocalDate day){
        if(!allowed(mode,h,a))return result(Status.DENIED);
        if(guard.requiresReconciliation())return result(Status.RECONCILIATION_REQUIRED);
        if(port==null)return result(Status.UNAVAILABLE);
        Instant start=now();
        if(!ordered(start,start))return block(mode,a);
        if(mode==Request.AUTO&&(day==null||!day.equals(LocalDate.ofInstant(start,JST))))return result(Status.NOT_DUE);
        var request=new RequestContext(mode,a,day,start);
        Preflight p;
        try{p=port.inspect(request);}catch(RuntimeException ex){return block(mode,a);}
        if(!allowed(mode,h,a))return result(Status.DENIED);
        Instant checked=now();
        if(p==null||!ordered(start,checked)||p.state()!=ExternalState.CONFIRMED_IDLE
                ||!RecoverySafetyPolicy.normalOperationCandidate(p.startup())||!p.trustedClock())return block(mode,a);
        if(!p.approvedExecution()||!valid(p.target())||!p.storageApproved()||!p.capacityConfirmed())return result(Status.UNAVAILABLE);
        if(mode==Request.AUTO&&(!p.autoDue()||!day.equals(LocalDate.ofInstant(checked,JST))))return result(Status.NOT_DUE);
        var local=guard.begin(mode,a,p.state());
        if(local.decision()!=BackupExecutionGuard.Decision.ACQUIRED)return result(switch(local.decision()){
            case BUSY->Status.BUSY;case DENIED->Status.DENIED;default->Status.RECONCILIATION_REQUIRED;});
        var lease=local.lease();Completion end=Completion.UNKNOWN;
        try{
            if(!allowed(mode,h,a)){end=Completion.CONFIRMED_FAILURE;return result(Status.DENIED);}
            Admission admission=port.admit(request,p);
            Instant admitted=now();
            if(admission==null||admission.state()==null||!ordered(checked,admitted))return result(Status.RECONCILIATION_REQUIRED);
            if(admission.state()!=AdmissionState.ACQUIRED){
                // Non-acquired may release only on definite refusal with no claimed durable ID.
                if(admission.backupId()!=0||admission.target()!=null||admission.startedAt()!=null)
                    return result(Status.RECONCILIATION_REQUIRED);
                Status status=switch(admission.state()){
                    case BUSY->Status.BUSY;case NOT_DUE->Status.NOT_DUE;case DENIED->Status.DENIED;
                    default->Status.RECONCILIATION_REQUIRED;};
                if(status!=Status.RECONCILIATION_REQUIRED)end=Completion.CONFIRMED_FAILURE;
                return result(status);
            }
            if(admission.backupId()<=0||!p.target().equals(admission.target())
                    ||!bounded(start,admission.startedAt(),admitted)||!allowed(mode,h,a))
                return result(Status.RECONCILIATION_REQUIRED);
            Capture c=port.capture(admission);
            Instant observed=now();
            if(!ordered(admitted,observed))return result(Status.RECONCILIATION_REQUIRED);
            // Once admitted, final history must be reconciled even if the staff session
            // subsequently expires: the adapter must not start a new job or expose data.
            FinishKind kind=mayRequestSuccess(c,admission,observed)?FinishKind.SUCCESS:
                    definitiveFailure(c)?FinishKind.FAILURE:null;
            if(kind==null)return result(Status.RECONCILIATION_REQUIRED);
            Receipt r=port.finish(admission,kind,c,event(request,kind,observed));
            if(!ordered(observed,now())||!validReceipt(r,admission,kind,c))return result(Status.RECONCILIATION_REQUIRED);
            if(kind==FinishKind.SUCCESS&&verify(c.expected(),c.observed(),c.expectedStorage(),c.observedStorage(),
                    evidence(c,r.historyCommitted()))!=BackupVerificationPolicy.Decision.MATCHED_STORAGE_EVIDENCE)
                return result(Status.RECONCILIATION_REQUIRED);
            end=kind==FinishKind.SUCCESS?Completion.CONFIRMED_SUCCESS:Completion.CONFIRMED_FAILURE;
            if(!allowed(mode,h,a))return result(Status.DENIED);
            return new Result(kind==FinishKind.SUCCESS?Status.STORAGE_VERIFIED_CANDIDATE:Status.CONFIRMED_FAILURE,admission.backupId());
        }catch(RuntimeException ex){return result(Status.RECONCILIATION_REQUIRED);}
        finally{guard.finish(lease,end);}
    }
}
