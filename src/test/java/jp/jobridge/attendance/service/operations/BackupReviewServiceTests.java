package jp.jobridge.attendance.service.operations;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.service.operations.BackupRetentionPolicy.Generation;
import jp.jobridge.attendance.service.operations.BackupReviewService.Proof;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.*;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.BackupWorkflowTests.*;

class BackupReviewServiceTests {
    final BackupReviewService service=new BackupReviewService();
    static Proof proof(long id,Instant at){
        var i=identity(id,at);return new Proof(i,i,STORAGE,STORAGE,new Evidence(true,true,true,true,true,true));
    }
    static final BackupRetentionPolicy.Evidence INVENTORY=new BackupRetentionPolicy.Evidence(true,true,true,true,true);
    static Generation generation(long id,Instant at,boolean restored,boolean inUse){return new Generation(id,at,at,true,restored,inUse);}
    static RecoveryEvidence recovered(){return new RecoveryEvidence(true,true,true,true,true,true,true,true,true,true,true,true,true,true,true);}
    @Test void imp08T41OldVerifiedOnlyCandidateAndNoDelete(){
        var old=generation(1,NOW.minus(Duration.ofDays(30)),true,false);
        var latest=generation(2,NOW,true,false);
        var r=service.retention(List.of(old,latest),2,NOW,NORMAL,proof(2,NOW),INVENTORY);
        assertFalse(r.blocked());assertEquals(Set.of(1L),r.candidates());
    }
    @Test void imp08T42T43NewStoredNotRestoredPreservesPrevious(){
        var old=generation(1,NOW.minus(Duration.ofDays(45)),true,false);
        var latest=generation(2,NOW,false,false);
        assertTrue(service.retention(List.of(old,latest),2,NOW,NORMAL,proof(2,NOW),INVENTORY).blocked());
        assertTrue(service.retention(List.of(old,latest),2,NOW,NORMAL,null,INVENTORY).blocked());
    }
    @Test void wrongProofIdOrRecoveryPointBlocksRetention(){
        var entries=List.of(generation(2,NOW,true,false));
        assertTrue(service.retention(entries,2,NOW,NORMAL,proof(1,NOW),INVENTORY).blocked());
        assertTrue(service.retention(entries,2,NOW,NORMAL,proof(2,NOW.minusSeconds(1)),INVENTORY).blocked());
    }
    @Test void imp08T40InUseOrUnapprovedInventoryNoDeletionCandidate(){
        var old=generation(1,NOW.minus(Duration.ofDays(40)),true,true);
        var latest=generation(2,NOW,true,false);
        assertEquals(Set.of(),service.retention(List.of(old,latest),2,NOW,NORMAL,proof(2,NOW),INVENTORY).candidates());
        var unapproved=new BackupRetentionPolicy.Evidence(true,true,true,true,false);
        assertTrue(service.retention(List.of(old,latest),2,NOW,NORMAL,proof(2,NOW),unapproved).blocked());
    }
    @Test void imp08T45T47T60RecoveryReviewNeedsCorrectStateAndProof(){
        assertTrue(service.administratorReview(State.RECOVERY_REQUIRED,1,proof(1,NOW),recovered()));
        assertFalse(service.administratorReview(State.NORMAL,1,proof(1,NOW),recovered()));
        assertFalse(service.administratorReview(State.RESTORE_IN_PROGRESS,1,proof(1,NOW),recovered()));
        assertFalse(service.administratorReview(State.RECOVERY_REQUIRED,2,proof(1,NOW),recovered()));
        assertFalse(service.administratorReview(State.RECOVERY_REQUIRED,1,null,recovered()));
    }
    @Test void imp08T53T58T59MissingCredentialQrOrExcelReconciliationBlocks(){
        var partial=new RecoveryEvidence(true,true,true,true,true,false,true,true,true,true,false,true,false,true,true);
        assertFalse(service.administratorReview(State.RECOVERY_REQUIRED,1,proof(1,NOW),partial));
    }
}
