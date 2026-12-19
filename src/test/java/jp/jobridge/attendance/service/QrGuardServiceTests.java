package jp.jobridge.attendance.service;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.repository.QrGuardRepository;
import jp.jobridge.attendance.repository.QrGuardRepository.*;
import jp.jobridge.attendance.repository.QrPunchRepository.*;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import static jp.jobridge.attendance.model.QrTerminalGuard.State.*;
import static jp.jobridge.attendance.service.QrCredentialServiceTests.*;
import static jp.jobridge.attendance.service.QrPunchServiceTests.BASE;

class QrGuardServiceTests {
    static final long T=7;
    static final String TOKEN=token(3), QR=OLD;
    static class Fake implements QrGuardRepository {
        long now=NOW, generation=1;
        QrTerminalGuard guard=new QrTerminalGuard(T,READY,null,null,null,null,NOW,1);
        StartupEvidence safety=new StartupEvidence(RecoverySafetyPolicy.State.NORMAL,true,true,true,true,true,true,true,true);
        KeyMaterial key=new KeyMaterial(1,new byte[32],true);
        boolean csrf=true, revoked, reject, missingTerminal, wrongRow, expireAfterLocks, manager=true, drained=true,
                resolved=true, attendanceChecked=true, scanChecked=true, auditChecked=true, reason=true;
        Stage failStage; Outcome failOutcome; boolean lostAfterCommit;
        int writes, punches, attendanceWrites, scanWrites;
        FinalRow finalRow;
        final List<Stage> calls=new ArrayList<>();
        final List<Audit> audits=new ArrayList<>();
        public synchronized <V> Completion<V> transact(long terminal,Stage stage,Work<V> work) {
            calls.add(stage);
            QrTerminalGuard old=guard;
            if(stage==failStage && !lostAfterCommit) return new Completion<>(failOutcome,null);
            class Tx implements Transaction {
                QrTerminalGuard next=old; Audit audit; Bundle bundle;
                public Context context() {
                    long issued=NOW-1000;
                    Terminal t=missingTerminal?null:new Terminal(T,"fixture",new TerminalAuthenticationService().hash(TOKEN),!revoked,
                        issued,issued+TerminalAuthenticationService.LIFETIME_MS,1,revoked?NOW:null,revoked?1L:null,generation);
                    return new Context(t,old,now,key,safety,csrf);
                }
                public void transition(QrTerminalGuard expected,QrTerminalGuard n,Audit a) {
                    assertEquals(old,expected); assertEquals(old.version()+1,n.version()); next=n; audit=a;
                }
                public Bundle preparePunch(Fence f,String raw) {
                    assertEquals(QR,raw);
                    var plan=new QrPunchService().plan(USER,T,now,reject?now-1:null,List.of(),BASE);
                    var saved=reject?null:plan.after(99);
                    var b=new Bundle(f,plan,saved,plan.resultCandidate(saved),reject?null:now,f.processingGuardVersion()+1);
                    if(expireAfterLocks) now+=30000;
                    return b;
                }
                public void savePunch(QrTerminalGuard expected,QrTerminalGuard n,Bundle b) {
                    transition(expected,n,Audit.RESULT_READY); bundle=b;
                }
                public FinalRow findFinal(String id) {
                    if(finalRow==null || !id.equals(finalRow.requestId())) return null;
                    return wrongRow?new FinalRow(T,generation,id,"c".repeat(64),finalRow.result()):finalRow;
                }
                public Reconciliation reconciliation() {
                    return new Reconciliation(1,old.version(),manager,drained,resolved,attendanceChecked,scanChecked,auditChecked,reason);
                }
            }
            Tx tx=new Tx(); V value=work.run(tx);
            if(value==null) return new Completion<>(Outcome.NOT_STARTED,null);
            // Fake commits atomically only after work succeeds; not a durability proof.
            if(tx.audit!=null) {guard=tx.next; audits.add(tx.audit); writes++;}
            if(tx.bundle!=null) {punches++; var b=tx.bundle; finalRow=new FinalRow(T,generation,b.fence().requestId(),b.fence().fingerprint(),b.result());
                if(b.saved()!=null) attendanceWrites++; if(b.scanAfterEpochMs()!=null) scanWrites++;}
            if(stage==failStage && lostAfterCommit) return new Completion<>(Outcome.UNKNOWN,null);
            return new Completion<>(Outcome.COMMITTED,value);
        }
    }
    final Fake db=new Fake();
    final QrGuardService service=new QrGuardService(db);
    QrGuardService.Reservation reserve(){ var r=service.reserve(T,TOKEN,QR); assertNotNull(r); return r; }
    QrGuardService.Display execute(QrGuardService.Reservation r){return service.execute(T,TOKEN,r.requestId(),QR,r.version());}
    QrGuardService.Display display(){var d=execute(reserve()); assertNotNull(d); assertNotNull(d.receipt()); return d;}
    void fail(Stage s,Outcome o,boolean lost){db.failStage=s;db.failOutcome=o;db.lostAfterCommit=lost;}
    @Test void normalFourStagesAndAtomicBundle(){var d=display(); assertEquals(QrPunchResult.Code.SUCCESS,d.result().code()); assertEquals(1,db.punches); assertEquals(1,db.attendanceWrites); assertEquals(1,db.scanWrites); db.now+=3000; assertTrue(service.acknowledge(T,TOKEN,d.receipt())); assertEquals(READY,db.guard.state()); assertEquals(List.of(Audit.RESERVED,Audit.PROCESSING,Audit.RESULT_READY,Audit.ACKNOWLEDGED),db.audits);}
    @Test void reserveOnlyOnceAcrossTabs(){reserve(); assertNull(new QrGuardService(db).reserve(T,TOKEN,QR)); assertEquals(1,db.writes);}
    @Test void noGuardDenies(){db.guard=null;assertNull(service.reserve(T,TOKEN,QR));assertEquals(0,db.writes);}
    @Test void missingTerminalDenies(){db.missingTerminal=true;assertNull(service.reserve(T,TOKEN,QR));}
    @Test void blockedInitialDenies(){db.guard=QrTerminalGuard.initial(T,NOW);assertNull(service.reserve(T,TOKEN,QR));}
    @Test void wrongTokenDenies(){assertNull(service.reserve(T,NEW,QR));}
    @Test void revokedDenies(){db.revoked=true;assertNull(service.reserve(T,TOKEN,QR));}
    @Test void csrfRequired(){db.csrf=false;assertNull(service.reserve(T,TOKEN,QR));}
    @Test void oldKeyCannotIssue(){db.key=new KeyMaterial(1,new byte[32],false);assertNull(service.reserve(T,TOKEN,QR));}
    @Test void restoreReadyNotTrusted(){db.safety=new StartupEvidence(RecoverySafetyPolicy.State.RESTORE_IN_PROGRESS,true,true,true,true,true,true,true,true);assertNull(service.reserve(T,TOKEN,QR));}
    @Test void eachGlobalSafetyFailureDenies(){for(int i=0;i<8;i++){db.safety=new StartupEvidence(RecoverySafetyPolicy.State.NORMAL,i!=0,i!=1,i!=2,i!=3,i!=4,i!=5,i!=6,i!=7);assertNull(service.reserve(T,TOKEN,QR));} assertEquals(0,db.writes);}
    @Test void reservationCommitUnknownNoId(){fail(Stage.RESERVE,Outcome.UNKNOWN,true);assertNull(service.reserve(T,TOKEN,QR));assertEquals(RESERVED,db.guard.state());assertTrue(service.writeFenced());assertNull(service.reserve(T,TOKEN,QR));}
    @Test void claimUnknownNoPunch(){var r=reserve();fail(Stage.CLAIM,Outcome.UNKNOWN,true);assertNull(execute(r));assertEquals(PROCESSING,db.guard.state());assertFalse(db.calls.contains(Stage.PUNCH));assertNull(new QrGuardService(db).execute(T,TOKEN,r.requestId(),QR,r.version()));}
    @Test void claimRollbackNoPunch(){var r=reserve();fail(Stage.CLAIM,Outcome.ROLLED_BACK,false);assertNull(execute(r));assertEquals(RESERVED,db.guard.state());assertFalse(db.calls.contains(Stage.PUNCH));}
    @Test void wrongGenerationDenies(){var r=reserve();db.generation++;assertNull(execute(r));assertEquals(RESERVED,db.guard.state());}
    @Test void wrongFingerprintDenies(){var r=reserve();assertNull(service.execute(T,TOKEN,r.requestId(),NEW,r.version()));assertEquals(RESERVED,db.guard.state());}
    @Test void wrongVersionDenies(){var r=reserve();assertNull(service.execute(T,TOKEN,r.requestId(),QR,r.version()+1));}
    @Test void expiresWithoutRelease(){var r=reserve();db.now+=30000;assertNull(execute(r));assertEquals(RESERVED,db.guard.state());assertNull(service.reserve(T,TOKEN,QR));}
    @Test void clockReverseDenied(){var r=reserve();db.now--;assertNull(execute(r));}
    @Test void expiryAfterBusinessLocksStops(){var r=reserve();db.expireAfterLocks=true;assertNull(execute(r));assertEquals(PROCESSING,db.guard.state());assertEquals(0,db.punches);}
    @Test void txBRollbackDoesNotRetry(){var r=reserve();fail(Stage.PUNCH,Outcome.ROLLED_BACK,false);assertNull(execute(r));assertEquals(PROCESSING,db.guard.state());assertEquals(0,db.punches);assertEquals(1,Collections.frequency(db.calls,Stage.PUNCH));}
    @Test void txBUnknownAfterCommitLookupOnly(){var r=reserve();fail(Stage.PUNCH,Outcome.UNKNOWN,true);assertNull(execute(r));assertEquals(RESULT_READY,db.guard.state());assertEquals(1,db.punches);assertNotNull(service.lookup(T,TOKEN,r.requestId(),QR));assertNull(execute(r));assertEquals(1,db.punches);}
    @Test void businessRejectNoAttendanceScan(){db.reject=true;var d=display();assertEquals(QrPunchResult.Code.COOLDOWN,d.result().code());assertEquals(0,db.attendanceWrites);assertEquals(0,db.scanWrites);assertEquals(RESULT_READY,db.guard.state());}
    @Test void lookupMissingNeverWrites(){var r=reserve();assertNull(service.lookup(T,TOKEN,r.requestId(),QR));assertEquals(1,db.writes);}
    @Test void lookupMismatchNeverReturnsResult(){var r=reserve();assertNotNull(execute(r));db.wrongRow=true;assertNull(service.lookup(T,TOKEN,r.requestId(),QR));}
    @Test void lookupExpiryBoundary(){var r=reserve();assertNotNull(execute(r));db.now+=86339999;assertNotNull(service.lookup(T,TOKEN,r.requestId(),QR));db.now++;assertNull(service.lookup(T,TOKEN,r.requestId(),QR));}
    @Test void ackTooEarly(){var d=display();db.now+=2999;assertFalse(service.acknowledge(T,TOKEN,d.receipt()));assertEquals(RESULT_READY,db.guard.state());}
    @Test void ackRequiresCsrfAndExactRow(){var d=display();db.now+=3000;db.csrf=false;assertFalse(service.acknowledge(T,TOKEN,d.receipt()));db.csrf=true;db.wrongRow=true;assertFalse(service.acknowledge(T,TOKEN,d.receipt()));}
    @Test void delayedAckCannotReleaseNewReservation(){var d=display();db.now+=3000;assertTrue(service.acknowledge(T,TOKEN,d.receipt()));reserve();assertFalse(service.acknowledge(T,TOKEN,d.receipt()));assertEquals(RESERVED,db.guard.state());}
    @Test void ackUnknownStopsEvenIfReady(){var d=display();db.now+=3000;fail(Stage.ACK,Outcome.UNKNOWN,true);assertFalse(service.acknowledge(T,TOKEN,d.receipt()));assertEquals(READY,db.guard.state());assertNull(service.reserve(T,TOKEN,QR));}
    @Test void receiptCannotBeUsedByAnotherInstance(){var d=display();db.now+=3000;assertFalse(new QrGuardService(db).acknowledge(T,TOKEN,d.receipt()));}
    @Test void oldResultCannotAckCurrentReservation(){var r=reserve();var d=execute(r);db.now+=3000;assertTrue(service.acknowledge(T,TOKEN,d.receipt()));reserve();var earlier=service.lookup(T,TOKEN,r.requestId(),QR);assertNotNull(earlier);assertNull(earlier.receipt());}
    @Test void administratorNeedsAllEvidence(){reserve();db.manager=false;assertFalse(service.reconcile(T,2));db.manager=true;db.drained=false;assertFalse(service.reconcile(T,2));db.drained=true;db.resolved=false;assertFalse(service.reconcile(T,2));db.resolved=true;db.attendanceChecked=false;assertFalse(service.reconcile(T,2));db.attendanceChecked=true;db.scanChecked=false;assertFalse(service.reconcile(T,2));db.scanChecked=true;db.auditChecked=false;assertFalse(service.reconcile(T,2));db.auditChecked=true;db.reason=false;assertFalse(service.reconcile(T,2));assertEquals(RESERVED,db.guard.state());}
    @Test void administratorExplicitVersionedRelease(){reserve();assertFalse(service.reconcile(T,1));assertTrue(service.reconcile(T,2));assertEquals(READY,db.guard.state());assertEquals(Audit.ADMIN_RECONCILED,db.audits.getLast());}
    @Test void administratorCannotBypassRestore(){reserve();db.safety=new StartupEvidence(RecoverySafetyPolicy.State.RECOVERY_REQUIRED,true,true,true,true,true,true,true,true);assertFalse(service.reconcile(T,2));}
    @Test void duplicateExecuteDoesNotPunchAgain(){var r=reserve();assertNotNull(execute(r));assertNull(execute(r));assertEquals(1,db.punches);}
}
