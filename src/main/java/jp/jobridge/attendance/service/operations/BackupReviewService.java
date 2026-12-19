package jp.jobridge.attendance.service.operations;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import jp.jobridge.attendance.service.operations.BackupRetentionPolicy.*;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Identity;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Storage;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.*;

/** Read-only combination of admitted evidence policies. Inputs must be obtained
 * from independent trusted observations, not a workflow status or raw DB row.
 * No deletion, restore, state write, readiness change or authority to resume. */
public final class BackupReviewService {
    public record Proof(Identity expected,Identity observed,Storage expectedStorage,Storage observedStorage,
                        BackupVerificationPolicy.Evidence evidence) {
        @Override public String toString(){return "BackupProof[REDACTED]";}
    }
    private static boolean matched(Proof p,long id){
        return p!=null&&p.expected()!=null&&p.expected().backupId()==id&&
                BackupVerificationPolicy.verify(p.expected(),p.observed(),p.expectedStorage(),p.observedStorage(),p.evidence())
                ==BackupVerificationPolicy.Decision.MATCHED_STORAGE_EVIDENCE;
    }
    public BackupRetentionPolicy.Assessment retention(List<Generation> generations,long newId,Instant now,
                StartupEvidence startup,Proof proof,BackupRetentionPolicy.Evidence inventory){
        if(!RecoverySafetyPolicy.normalOperationCandidate(startup)||!matched(proof,newId)||generations==null)
            return new BackupRetentionPolicy.Assessment(Set.of(),true);
        // Bind the new verified recovery point to the inventory entry before eligibility.
        boolean same=generations.stream().anyMatch(g->g!=null&&g.id()==newId
                &&proof.expected().acquiredAt().equals(g.acquiredAt()));
        if(!same)return new BackupRetentionPolicy.Assessment(Set.of(),true);
        return new BackupRetentionPolicy().evaluate(generations,newId,now,inventory);
    }
    /** Evidence must be bound by the caller to the same attempted isolated restoration.
     * Eligibility for review is NOT authorization or transition to NORMAL. */
    public boolean administratorReview(State state,long restoredId,Proof proof,RecoveryEvidence recovery){
        return matched(proof,restoredId)&&RecoverySafetyPolicy.eligibleForAdministratorReview(state,recovery);
    }
}
