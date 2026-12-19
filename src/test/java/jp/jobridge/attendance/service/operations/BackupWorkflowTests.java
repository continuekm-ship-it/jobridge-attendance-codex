package jp.jobridge.attendance.service.operations;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import jp.jobridge.attendance.repository.operations.BackupWorkflowPort;
import jp.jobridge.attendance.repository.operations.BackupWorkflowPort.*;
import jp.jobridge.attendance.service.operations.BackupExecutionGuard.ExternalState;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.*;
import jp.jobridge.attendance.service.operations.BackupWorkflow.Status;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.*;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.*;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.service.SessionService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BackupWorkflowTests {
    static final Instant NOW=Instant.parse("2026-12-16T09:00:00Z");
    static final LocalDate DAY=LocalDate.of(2026,12,16);
    static final Target TARGET=new Target("MariaDB","11.8","V005","a".repeat(64),"b".repeat(64),"candidate","fixture-key-id");
    static final Storage STORAGE=new Storage(100,"c".repeat(64));
    static final StartupEvidence NORMAL=new StartupEvidence(State.NORMAL,true,true,true,true,true,true,true,true);
    static Identity identity(long id,Instant at){return new Identity(id,at,TARGET.product(),TARGET.version(),TARGET.schema(),
            TARGET.jarHash(),TARGET.configurationHash(),TARGET.formatId(),TARGET.keyId());}
    static Capture complete(long id){var i=identity(id,NOW);return new Capture(CaptureState.COMPLETE,i,i,STORAGE,STORAGE,
            true,true,true,true,true,true,true);}
    static Capture failed(){return new Capture(CaptureState.FAILED,null,null,null,null,false,false,false,false,true,true,true);}
    static Preflight ready(){return new Preflight(ExternalState.CONFIRMED_IDLE,NORMAL,TARGET,true,true,true,true,true);}
    static final class FixedClock extends Clock {
        volatile Instant at=NOW;
        public ZoneId getZone(){return ZoneOffset.UTC;}
        public Clock withZone(ZoneId z){return Clock.fixed(at,z);}
        public Instant instant(){return at;}
    }
    /** Fake atomic admission only; no external calls. */
    static final class Fake implements BackupWorkflowPort {
        int inspections,admissions,captures,finishes;
        volatile Preflight pre=ready();volatile AdmissionState admission=AdmissionState.ACQUIRED;
        volatile Capture next=complete(1);volatile Confirmation audit=Confirmation.CONFIRMED;
        boolean history=true,wrongId=false,wrongTarget=false,throwInspect=false,throwAdmit=false,throwCapture=false,throwFinish=false;
        boolean running=false;Set<LocalDate> autoDays=new HashSet<>();Event event;FinishKind kind;
        Runnable afterInspect=()->{},afterAdmit=()->{},afterCapture=()->{},afterFinish=()->{};
        public Preflight inspect(RequestContext r){inspections++;if(throwInspect)throw new IllegalStateException("synthetic");afterInspect.run();return pre;}
        public synchronized Admission admit(RequestContext r,Preflight p){
            admissions++;if(throwAdmit)throw new IllegalStateException("synthetic");
            if(admission!=AdmissionState.ACQUIRED)return new Admission(admission,0,null,null);
            if(running)return new Admission(AdmissionState.BUSY,0,null,null);
            if(r.mode()==BackupExecutionGuard.Request.AUTO&&!autoDays.add(r.dueDay()))return new Admission(AdmissionState.NOT_DUE,0,null,null);
            running=true;afterAdmit.run();
            var t=wrongTarget?new Target("MySQL",TARGET.version(),TARGET.schema(),TARGET.jarHash(),
                    TARGET.configurationHash(),TARGET.formatId(),TARGET.keyId()):TARGET;
            return new Admission(AdmissionState.ACQUIRED,1,t,NOW);
        }
        public Capture capture(Admission a){captures++;if(throwCapture)throw new IllegalStateException("synthetic");afterCapture.run();return next;}
        public synchronized Receipt finish(Admission a,FinishKind k,Capture c,Event e){
            finishes++;event=e;kind=k;if(throwFinish)throw new IllegalStateException("synthetic");
            if(history&&audit==Confirmation.CONFIRMED&&!wrongId)running=false;
            afterFinish.run();
            return new Receipt(wrongId?2:a.backupId(),k,history,audit,k==FinishKind.SUCCESS?c.expected():null,
                    k==FinishKind.SUCCESS?c.expectedStorage():null);
        }
    }
    final OperationsServiceTests.Staff staff=new OperationsServiceTests.Staff();
    final FixedClock clock=new FixedClock();final SessionService sessions=new SessionService(staff,clock);
    final Fake fake=new Fake();final BackupWorkflow workflow=new BackupWorkflow(fake,sessions,clock);
    private BackupWorkflow.Result manual(){var a=staff.actor();return workflow.manual(sessions.open(a),a);}
    private void noExecution(){assertEquals(0,fake.captures);assertEquals(0,fake.finishes);}
    private void blocked(){assertTrue(workflow.requiresReconciliation());int n=fake.admissions;assertEquals(Status.RECONCILIATION_REQUIRED,workflow.automatic(DAY).status());assertEquals(n,fake.admissions);}

    @Test void imp08T17ApprovedCurrentDayAutoAndSystemAudit(){
        var r=workflow.automatic(DAY);assertEquals(Status.STORAGE_VERIFIED_CANDIDATE,r.status());assertEquals(Long.valueOf(1),r.backupId());
        assertEquals(Subject.SYSTEM,fake.event.actor().subject());assertNull(fake.event.actor().id());
        assertEquals(Operation.BACKUP_AUTO,fake.event.operation());assertEquals(FinishKind.SUCCESS,fake.kind);
        assertEquals(1,fake.captures);assertEquals(1,fake.finishes);
    }
    @Test void imp08T18StaffManualAndTypedAudit(){
        staff.role=StaffRole.STAFF;assertEquals(Status.STORAGE_VERIFIED_CANDIDATE,manual().status());
        assertEquals(Subject.STAFF,fake.event.actor().subject());assertEquals(Long.valueOf(1),fake.event.actor().id());
        assertEquals(Operation.BACKUP_MANUAL,fake.event.operation());
    }
    @Test void imp08T19MissingForcedAndRevokedActorDeniedBeforePort(){
        assertEquals(Status.DENIED,workflow.manual(null,null).status());
        var a=staff.actor();var h=sessions.open(a);staff.version++;
        assertEquals(Status.DENIED,workflow.manual(h,a).status());staff.forced=true;
        assertEquals(Status.DENIED,workflow.manual(h,staff.actor()).status());
        assertEquals(0,fake.inspections);noExecution();
    }
    @Test void missingPortNoFakeSuccess(){
        assertEquals(Status.UNAVAILABLE,new BackupWorkflow(null,sessions,clock).automatic(DAY).status());noExecution();
    }
    @Test void imp08T21OnlyCurrentJstDayAndAtomicDedupAcrossInstances(){
        assertEquals(Status.NOT_DUE,workflow.automatic(DAY.minusDays(1)).status());
        assertEquals(Status.NOT_DUE,workflow.automatic(DAY.plusDays(1)).status());assertEquals(0,fake.inspections);
        assertEquals(Status.STORAGE_VERIFIED_CANDIDATE,workflow.automatic(DAY).status());
        var restart=new BackupWorkflow(fake,sessions,clock);
        assertEquals(Status.NOT_DUE,restart.automatic(DAY).status());assertEquals(1,fake.captures);
    }
    @Test void noApprovedScheduleNoAdmission(){
        fake.pre=new Preflight(ExternalState.CONFIRMED_IDLE,NORMAL,TARGET,true,true,false,true,true);
        assertEquals(Status.NOT_DUE,workflow.automatic(DAY).status());assertEquals(0,fake.admissions);noExecution();
    }
    @Test void imp08T20ConcurrentAutoManualOnlyOneCapture()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        fake.afterCapture=()->{entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException();}
            catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IllegalStateException();}};
        var pool=Executors.newSingleThreadExecutor();
        try{
            var pending=pool.submit(()->workflow.automatic(DAY));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            assertEquals(Status.BUSY,manual().status());
            assertEquals(1,fake.admissions);
            var other=new BackupWorkflow(fake,sessions,clock);var a=staff.actor();
            assertEquals(Status.BUSY,other.manual(sessions.open(a),a).status());
            release.countDown();assertEquals(Status.STORAGE_VERIFIED_CANDIDATE,pending.get(5,TimeUnit.SECONDS).status());
            assertEquals(1,fake.captures);
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test void imp08T22WrongTargetAtAdmissionNeverCapture(){
        fake.wrongTarget=true;assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());noExecution();blocked();
    }
    @Test void unapprovedTargetOrCapacityNeverAdmit(){
        fake.pre=new Preflight(ExternalState.CONFIRMED_IDLE,NORMAL,TARGET,false,true,true,true,true);
        assertEquals(Status.UNAVAILABLE,manual().status());
        fake.pre=new Preflight(ExternalState.CONFIRMED_IDLE,NORMAL,TARGET,true,true,true,false,true);
        assertEquals(Status.UNAVAILABLE,manual().status());
        fake.pre=new Preflight(ExternalState.CONFIRMED_IDLE,NORMAL,TARGET,true,true,true,true,false);
        assertEquals(Status.UNAVAILABLE,manual().status());assertEquals(0,fake.admissions);noExecution();
    }
    @Test void imp08T26ConfirmedFailureNoSuccessAndOldGenerationPreserved(){
        fake.next=failed();assertEquals(Status.CONFIRMED_FAILURE,manual().status());
        assertEquals(FinishKind.FAILURE,fake.kind);assertEquals(Result.FAILURE,fake.event.result());
        assertFalse(workflow.requiresReconciliation());
    }
    @Test void imp08T26PartialOrUncertainCaptureDoesNotFinalize(){
        fake.next=new Capture(CaptureState.FAILED,null,null,null,null,false,false,false,false,false,true,false);
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(0,fake.finishes);blocked();
    }
    @Test void imp08T32T33WrongHashOrGenerationDoesNotFinalize(){
        var i=identity(2,NOW);var c=complete(1);
        fake.next=new Capture(CaptureState.COMPLETE,c.expected(),i,STORAGE,new Storage(100,"d".repeat(64)),true,true,true,true,true,true,true);
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(0,fake.finishes);blocked();
    }
    @Test void notAuthenticatedOrNotAtomicNeverSuccess(){
        var c=complete(1);fake.next=new Capture(CaptureState.COMPLETE,c.expected(),c.observed(),STORAGE,STORAGE,true,false,true,false,true,true,true);
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(0,fake.finishes);blocked();
    }
    @Test void imp08T38HistoryFailureAfterFileConfirmedNoAutomaticRetry(){
        fake.history=false;assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(1,fake.finishes);blocked();
    }
    @Test void auditUnknownNeverConfirmed(){
        fake.audit=Confirmation.UNKNOWN;assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());blocked();
    }
    @Test void mismatchedReceiptNeverConfirmed(){
        fake.wrongId=true;var r=manual();assertEquals(Status.RECONCILIATION_REQUIRED,r.status());assertNull(r.backupId());blocked();
    }
    @Test void imp08T39ExistingRunningBlocksRestartWithoutExecution(){
        fake.pre=new Preflight(ExternalState.RUNNING,NORMAL,TARGET,true,true,true,true,true);
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(0,fake.admissions);noExecution();blocked();
    }
    @Test void recoveryInProgressOrClockUntrustedBlocks(){
        fake.pre=new Preflight(ExternalState.CONFIRMED_IDLE,new StartupEvidence(State.RESTORE_IN_PROGRESS,true,true,true,true,true,true,true,true),TARGET,true,true,true,true,true);
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());noExecution();blocked();
    }
    @Test void unusableClockDoesNotReachAdapter(){
        clock.at=Instant.MAX;
        assertEquals(Status.RECONCILIATION_REQUIRED,workflow.automatic(DAY).status());
        assertEquals(0,fake.inspections);noExecution();blocked();
    }
    @Test void clockRollbackAfterCaptureNoFinalization(){
        fake.afterCapture=()->clock.at=NOW.minusSeconds(1);
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(0,fake.finishes);blocked();
    }
    @Test void unknownAdmissionOrThrownOperationDoesNotRetry(){
        fake.throwAdmit=true;assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());noExecution();blocked();
    }
    @Test void captureExceptionAndFinishExceptionBothBlockWithoutRetry(){
        fake.throwCapture=true;assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());assertEquals(0,fake.finishes);blocked();
        var other=new Fake();other.throwFinish=true;var w=new BackupWorkflow(other,sessions,clock);
        assertEquals(Status.RECONCILIATION_REQUIRED,w.automatic(DAY).status());assertEquals(1,other.finishes);
        assertTrue(w.requiresReconciliation());
    }
    @Test void revalidateBeforeAdmissionAndAfterAdmission(){
        fake.afterInspect=()->staff.version++;
        assertEquals(Status.DENIED,manual().status());assertEquals(0,fake.admissions);
        fake.afterInspect=()->{};fake.afterAdmit=()->staff.version++;
        assertEquals(Status.RECONCILIATION_REQUIRED,manual().status());noExecution();blocked();
    }
    @Test void revocationAfterCaptureReconcilesButDoesNotDisclose(){
        fake.afterCapture=()->staff.version++;
        var r=manual();assertEquals(Status.DENIED,r.status());assertNull(r.backupId());
        assertEquals(1,fake.finishes);assertFalse(workflow.requiresReconciliation());
    }
}
