package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.*;
import java.time.*;
import org.junit.jupiter.api.Test;

class RecoverySafetyPolicyTests {
    private static final Instant NOW=Instant.parse("2026-12-16T00:00:00Z");
    private static StartupEvidence start(State state,int fail) {
        return new StartupEvidence(state,fail!=0,fail!=1,fail!=2,fail!=3,fail!=4,fail!=5,fail!=6,fail!=7);
    }
    private static RecoveryEvidence recovery(int fail) {
        return new RecoveryEvidence(fail!=0,fail!=1,fail!=2,fail!=3,fail!=4,fail!=5,fail!=6,fail!=7,
                fail!=8,fail!=9,fail!=10,fail!=11,fail!=12,fail!=13,fail!=14);
    }
    @Test void imp08T66ExternalUnknownOrAnySafetyConditionStops() {
        assertFalse(normalOperationCandidate(null));
        assertFalse(normalOperationCandidate(start(null,-1)));
        for(int fail=0;fail<8;fail++) assertFalse(normalOperationCandidate(start(State.NORMAL,fail)));
        assertTrue(normalOperationCandidate(start(State.NORMAL,-1)));
    }
    @Test void imp08T65MaintenanceRestoreOrRecoveryNeverNormal() {
        for(var s:new State[]{State.MAINTENANCE,State.RESTORE_IN_PROGRESS,State.RECOVERY_REQUIRED})
            assertFalse(normalOperationCandidate(start(s,-1)));
    }
    @Test void imp08T60OnlyAllEvidenceAllowsAdministratorReviewNotAutoResume() {
        for(int fail=0;fail<15;fail++) assertFalse(eligibleForAdministratorReview(State.RECOVERY_REQUIRED,recovery(fail)));
        assertFalse(eligibleForAdministratorReview(State.RESTORE_IN_PROGRESS,recovery(-1)));
        assertFalse(eligibleForAdministratorReview(State.NORMAL,recovery(-1)));
        assertFalse(eligibleForAdministratorReview(State.RECOVERY_REQUIRED,null));
        assertTrue(eligibleForAdministratorReview(State.RECOVERY_REQUIRED,recovery(-1)));
        assertFalse(normalOperationCandidate(start(State.RECOVERY_REQUIRED,-1)));
    }
    @Test void imp08T67UntrustedClockCannotEnableOperationOrRpo() {
        assertFalse(normalOperationCandidate(start(State.NORMAL,1)));
        assertEquals(Assessment.UNKNOWN,rpo(NOW,NOW,false));
        assertEquals(Assessment.UNKNOWN,rpo(NOW,NOW.plusMillis(1),true));
    }
    @Test void imp08T75RpoUsesRecoveryPointNotFinishBoundary() {
        assertEquals(Assessment.WITHIN_TARGET,rpo(NOW,NOW.minus(Duration.ofHours(24)),true));
        assertEquals(Assessment.EXCEEDED,rpo(NOW,NOW.minus(Duration.ofHours(24)).minusMillis(1),true));
        assertEquals(Assessment.UNKNOWN,rpo(NOW,null,true));
    }
    @Test void imp08T76RtoUsesSafeResumeNotRestoreFinishBoundary() {
        assertEquals(Assessment.WITHIN_TARGET,rto(NOW,NOW.plus(Duration.ofHours(4)),true));
        assertEquals(Assessment.EXCEEDED,rto(NOW,NOW.plus(Duration.ofHours(4)).plusMillis(1),true));
        assertEquals(Assessment.UNKNOWN,rto(NOW,null,true));
        assertEquals(Assessment.UNKNOWN,rto(NOW,NOW.minusMillis(1),true));
    }
    @Test void imp08T72T73T74PaperUnknownNeverInventedOrDuplicated() {
        assertEquals(PaperAction.NO_REGISTER,paper(PaperEvidence.CONFIRMED_MATCH));
        assertEquals(PaperAction.MANUAL_REVIEW_FOR_ENTRY,paper(PaperEvidence.CONFIRMED_MISSING));
        assertEquals(PaperAction.EXISTING_CORRECTION_REVIEW,paper(PaperEvidence.CONFIRMED_DIFFERENCE));
        assertEquals(PaperAction.HOLD,paper(PaperEvidence.UNKNOWN));
        assertEquals(PaperAction.HOLD,paper(null));
    }
}
