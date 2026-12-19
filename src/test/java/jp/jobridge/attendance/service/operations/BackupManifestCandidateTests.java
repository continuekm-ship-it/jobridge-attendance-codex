package jp.jobridge.attendance.service.operations;

import java.time.Instant;
import java.util.*;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Identity;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Storage;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Evidence;
import jp.jobridge.attendance.service.operations.BackupCryptoCandidate.KeyMaterial;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.BackupCryptoCandidateTests.*;

class BackupManifestCandidateTests {
    static Identity replace(long id,Instant at,String product,String version,String schema,String jar,String config,String format,String key){
        return new Identity(id,at,product,version,schema,jar,config,format,key);
    }
    @Test void canonicalBytesStableAndUnambiguous(){
        byte[] a=BackupManifestCandidate.canonical(ID);assertEquals(256,a.length);
        assertTrue(Arrays.equals(a,BackupManifestCandidate.canonical(ID)));
        a[0]^=1;assertFalse(Arrays.equals(a,BackupManifestCandidate.canonical(ID)));
        var x=replace(42,AT,"MariaDB","1-2","3",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId());
        var y=replace(42,AT,"MariaDB","1","2-3",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId());
        assertFalse(Arrays.equals(BackupManifestCandidate.canonical(x),BackupManifestCandidate.canonical(y)));
    }
    @Test void imp08T33EachValidChangedManifestFieldRejectsOriginalEnvelope(){
        var variants=List.of(
          replace(43,AT,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT.plusNanos(1),"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MySQL","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.9","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V006",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V005","d".repeat(64),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V005",ID.jarSha256(),"d".repeat(64),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),"other-key"));
        for(var v:variants){
            assertTrue(BackupManifestCandidate.valid(v));
            assertFalse(Arrays.equals(BackupManifestCandidate.canonical(ID),BackupManifestCandidate.canonical(v)));
            rejected(openVector(v,new KeyMaterial(v.keyId(),key().key())));
        }
    }
    @Test void unsupportedVersionOrUntrustedMetadataDoesNotParticipate(){
        for(var v:Arrays.asList(null,
          replace(0,AT,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,Instant.MAX,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,Instant.EPOCH.minusNanos(1),"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"OtherDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","../secret","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","日本語",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V005","a".repeat(63),ID.configurationSha256(),ID.formatId(),ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),"different-format",ID.keyId()),
          replace(42,AT,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),"x".repeat(65)))){
            assertFalse(BackupManifestCandidate.valid(v));assertThrows(IllegalArgumentException.class,()->BackupManifestCandidate.canonical(v));
            rejected(openVector(v,key()));rejected(BackupCryptoCandidate.seal(v,key(),DATA,k->{throw new AssertionError("reservation called");}));
        }
    }
    @Test void successfulCryptoAloneDoesNotSatisfyExistingStorageVerification(){
        var opened=openVector(ID,key());assertEquals(BackupCryptoCandidate.Status.READY,opened.status());
        try(var value=opened.data()){assertTrue(Arrays.equals(DATA,value.bytes()));}
        Storage s=new Storage(vector().length,HASH);
        // Only authenticated metadata and exact outer evidence verified here; the remaining
        // capture/history/atomic file/plaintext handling conditions are not established.
        var incomplete=new Evidence(false,true,true,false,false,false);
        assertEquals(BackupVerificationPolicy.Decision.REJECTED,BackupVerificationPolicy.verify(ID,ID,s,s,incomplete));
    }
    @Test void matchingCiphertextDoesNotAuthorizeDifferentGenerationOrRestore(){
        Storage s=new Storage(vector().length,HASH);
        var other=replace(43,AT,"MariaDB","11.8","V005",ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId());
        var allFixture=new Evidence(true,true,true,true,true,true);
        assertEquals(BackupVerificationPolicy.Decision.REJECTED,BackupVerificationPolicy.verify(ID,other,s,s,allFixture));
        var proof=new BackupReviewService.Proof(ID,ID,s,s,allFixture);
        assertFalse(new BackupReviewService().administratorReview(RecoverySafetyPolicy.State.RECOVERY_REQUIRED,42,proof,null));
    }
}
