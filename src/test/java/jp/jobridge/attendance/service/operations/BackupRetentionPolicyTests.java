package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.BackupRetentionPolicy.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class BackupRetentionPolicyTests {
    private static final Instant NOW=Instant.parse("2026-12-16T00:00:00Z");
    private static final Evidence OK=new Evidence(true,true,true,true,true);
    private final BackupRetentionPolicy policy=new BackupRetentionPolicy();
    private static Generation generation(long id, long ageMs, boolean stored, boolean restored, boolean inUse) {
        Instant finished=NOW.minusMillis(ageMs); return new Generation(id,finished.minusMillis(100),finished,stored,restored,inUse);
    }
    @Test void imp08T41ThirtyDaysMeasuredFromFinish() {
        long days=MINIMUM.toMillis();
        var a=generation(1,days-1,true,true,false);var b=generation(2,days,true,true,false);
        var newest=generation(3,0,true,true,false);
        assertEquals(Set.of(2L),policy.evaluate(List.of(a,b,newest),3,NOW,OK).candidates());
    }
    @Test void imp08T42LastNormalNeverSelectedEvenAfterThirtyDays() {
        var old=generation(1,MINIMUM.toMillis()+1,true,true,false);
        assertEquals(Set.of(),policy.evaluate(List.of(old),1,NOW,OK).candidates());
        assertTrue(policy.evaluate(List.of(old),2,NOW,OK).blocked());
    }
    @Test void imp08T43FailedNewBackupOrMissingRestoreProofBlocksAll() {
        var old=generation(1,MINIMUM.toMillis()+1,true,true,false);
        for(var newest:List.of(generation(2,0,false,false,false),generation(2,0,true,false,false))){
            var a=policy.evaluate(List.of(old,newest),2,NOW,OK);
            assertTrue(a.blocked());assertTrue(a.candidates().isEmpty());
        }
        assertTrue(policy.evaluate(List.of(old,generation(2,0,true,true,false)),2,NOW,new Evidence(true,true,false,true,true)).blocked());
    }
    @Test void imp08T40UsedGenerationAndUnverifiedGenerationProtected() {
        var used=generation(1,MINIMUM.toMillis(),true,true,true);
        var unverified=generation(2,MINIMUM.toMillis(),true,false,false);
        var newest=generation(3,0,true,true,false);
        assertTrue(policy.evaluate(List.of(used,unverified,newest),3,NOW,OK).candidates().isEmpty());
    }
    @Test void imp08T44NoApprovedPolicyNoCandidate() {
        var old=generation(1,MINIMUM.toMillis(),true,true,false);
        var newest=generation(2,0,true,true,false);
        assertTrue(policy.evaluate(List.of(old,newest),2,NOW,new Evidence(true,true,true,true,false)).blocked());
        assertTrue(policy.evaluate(List.of(old,newest),2,NOW,new Evidence(false,true,true,true,true)).blocked());
        assertTrue(policy.evaluate(List.of(old,newest),2,NOW,new Evidence(true,false,true,true,true)).blocked());
        assertTrue(policy.evaluate(List.of(old,newest),2,NOW,new Evidence(true,true,true,false,true)).blocked());
    }
    @Test void corruptOrNewerNormalEvidenceFailsClosedAndTiesProtected() {
        var old=generation(1,MINIMUM.toMillis(),true,true,false);
        var newer=generation(2,0,true,true,false);
        assertTrue(policy.evaluate(List.of(old,old),1,NOW,OK).blocked());
        assertTrue(policy.evaluate(List.of(old,newer),1,NOW,OK).blocked());
        var tie=generation(3,0,true,true,false);
        assertEquals(Set.of(1L),policy.evaluate(List.of(tie,newer,old),2,NOW,OK).candidates());
        assertEquals(Set.of(1L),policy.evaluate(List.of(newer,tie,old),2,NOW,OK).candidates());
        assertTrue(policy.evaluate(List.of(new Generation(3,NOW,NOW.plusMillis(1),true,true,false)),3,NOW,OK).blocked());
    }
}
