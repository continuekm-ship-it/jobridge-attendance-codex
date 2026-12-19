package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.BackupExecutionGuard.*;
import java.util.concurrent.*;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.Test;

class BackupExecutionGuardTests {
    private static final StaffPrincipal STAFF=new StaffPrincipal(4,StaffRole.STAFF,1,false);
    @Test void imp08T18StaffManualCandidateAndAdminCandidate() {
        for(StaffRole role:StaffRole.values()){
            var g=new BackupExecutionGuard();
            var a=g.begin(Request.MANUAL,new StaffPrincipal(4,role,1,false),ExternalState.CONFIRMED_IDLE);
            assertEquals(Decision.ACQUIRED,a.decision());assertNotNull(a.lease());
        }
    }
    @Test void imp08T19MissingOrRestrictedActorDenied() {
        var g=new BackupExecutionGuard();
        assertEquals(Decision.DENIED,g.begin(Request.MANUAL,null,ExternalState.CONFIRMED_IDLE).decision());
        assertEquals(Decision.DENIED,g.begin(Request.MANUAL,new StaffPrincipal(4,StaffRole.ADMIN,1,true),ExternalState.CONFIRMED_IDLE).decision());
        assertEquals(Decision.DENIED,g.begin(Request.AUTO,STAFF,ExternalState.CONFIRMED_IDLE).decision());
    }
    @Test void imp08T20ConcurrentAutoManualOnlyOneLocalLease() throws Exception {
        var g=new BackupExecutionGuard();
        var pool=Executors.newFixedThreadPool(2);
        var start=new CountDownLatch(1);
        try {
            var auto=pool.submit(()->{start.await();return g.begin(Request.AUTO,null,ExternalState.CONFIRMED_IDLE);});
            var manual=pool.submit(()->{start.await();return g.begin(Request.MANUAL,STAFF,ExternalState.CONFIRMED_IDLE);});
            start.countDown();
            var a=auto.get(5,TimeUnit.SECONDS);var b=manual.get(5,TimeUnit.SECONDS);
            assertEquals(1,(a.decision()==Decision.ACQUIRED?1:0)+(b.decision()==Decision.ACQUIRED?1:0));
            assertEquals(1,(a.decision()==Decision.BUSY?1:0)+(b.decision()==Decision.BUSY?1:0));
        } finally { pool.shutdownNow(); }
    }
    @Test void imp08T39RunningOrUnknownCannotAutoRecover() {
        for(var state:new ExternalState[]{null,ExternalState.RUNNING,ExternalState.UNKNOWN,ExternalState.MAINTENANCE}){
            var g=new BackupExecutionGuard();
            assertEquals(Decision.BLOCKED,g.begin(Request.AUTO,null,state).decision());
            assertTrue(g.requiresReconciliation());
            assertEquals(Decision.BLOCKED,g.begin(Request.MANUAL,STAFF,ExternalState.CONFIRMED_IDLE).decision());
        }
    }
    @Test void imp08T38UnknownCompletionBlocksUntilExternalReconciliation() {
        var g=new BackupExecutionGuard(); var a=g.begin(Request.MANUAL,STAFF,ExternalState.CONFIRMED_IDLE);
        assertFalse(g.finish(a.lease(),Completion.UNKNOWN));assertTrue(g.requiresReconciliation());
        assertEquals(Decision.BLOCKED,g.begin(Request.AUTO,null,ExternalState.CONFIRMED_IDLE).decision());
    }
    @Test void staleOrForeignLeaseCannotReleaseActiveBackup() {
        var g=new BackupExecutionGuard();var other=new BackupExecutionGuard();
        var a=g.begin(Request.AUTO,null,ExternalState.CONFIRMED_IDLE);
        var b=other.begin(Request.AUTO,null,ExternalState.CONFIRMED_IDLE);
        assertFalse(g.finish(b.lease(),Completion.CONFIRMED_SUCCESS));
        assertEquals(Decision.BUSY,g.begin(Request.MANUAL,STAFF,ExternalState.CONFIRMED_IDLE).decision());
        assertTrue(g.finish(a.lease(),Completion.CONFIRMED_FAILURE));
        var c=g.begin(Request.MANUAL,STAFF,ExternalState.CONFIRMED_IDLE);
        assertEquals(Decision.ACQUIRED,c.decision());
        assertFalse(g.finish(a.lease(),Completion.CONFIRMED_SUCCESS));
        assertEquals(Decision.BUSY,g.begin(Request.AUTO,null,ExternalState.CONFIRMED_IDLE).decision());
    }
}
