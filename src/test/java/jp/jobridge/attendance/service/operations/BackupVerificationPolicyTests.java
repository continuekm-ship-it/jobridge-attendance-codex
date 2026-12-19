package jp.jobridge.attendance.service.operations;

import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.operations.BackupVerificationPolicy.*;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class BackupVerificationPolicyTests {
    private static final Identity ID=new Identity(1,Instant.EPOCH,"MariaDB","candidate-version","1","a".repeat(64),"d".repeat(64),"candidate-format","fixture-key-id");
    private static final Storage FILE=new Storage(100,"b".repeat(64));
    private static final Evidence OK=new Evidence(true,true,true,true,true,true);
    @Test void distinctStorageEvidenceMatchIsNotRestoreProof() {
        assertEquals(Decision.MATCHED_STORAGE_EVIDENCE,verify(ID,ID,FILE,FILE,OK));
    }
    @Test void imp08T32HashOrSizeMismatchRejected() {
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,new Storage(101,FILE.sha256()),OK));
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,new Storage(100,"c".repeat(64)),OK));
        assertEquals(Decision.REJECTED,verify(ID,ID,new Storage(0,FILE.sha256()),new Storage(0,FILE.sha256()),OK));
    }
    @Test void imp08T33ManifestMismatchAndHashAloneRejected() {
        var other=new Identity(2,ID.acquiredAt(),ID.dbProduct(),ID.dbVersion(),ID.schemaVersion(),ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId());
        assertEquals(Decision.REJECTED,verify(ID,other,FILE,FILE,OK));
        var config=new Identity(1,ID.acquiredAt(),ID.dbProduct(),ID.dbVersion(),ID.schemaVersion(),ID.jarSha256(),"e".repeat(64),ID.formatId(),ID.keyId());
        assertEquals(Decision.REJECTED,verify(ID,config,FILE,FILE,OK));
        var format=new Identity(1,ID.acquiredAt(),ID.dbProduct(),ID.dbVersion(),ID.schemaVersion(),ID.jarSha256(),ID.configurationSha256(),"other-format",ID.keyId());
        assertEquals(Decision.REJECTED,verify(ID,format,FILE,FILE,OK));
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,FILE,new Evidence(true,false,true,true,true,true)));
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,FILE,new Evidence(true,true,false,true,true,true)));
    }
    @Test void imp08T26IncompleteDumpOrUncertainFileOrHistoryRejected() {
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,FILE,new Evidence(false,true,true,true,true,true)));
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,FILE,new Evidence(true,true,true,false,true,true)));
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,FILE,new Evidence(true,true,true,true,false,true)));
        assertEquals(Decision.REJECTED,verify(ID,ID,FILE,FILE,new Evidence(true,true,true,true,true,false)));
    }
    @Test void imp08T47WrongKeyOrVersionRejectedWithoutExposingMetadata() {
        var other=new Identity(1,ID.acquiredAt(),ID.dbProduct(),ID.dbVersion(),ID.schemaVersion(),ID.jarSha256(),ID.configurationSha256(),ID.formatId(),"other");
        assertEquals(Decision.REJECTED,verify(ID,other,FILE,FILE,OK));
        var version=new Identity(1,ID.acquiredAt(),ID.dbProduct(),"wrong-version",ID.schemaVersion(),ID.jarSha256(),ID.configurationSha256(),ID.formatId(),ID.keyId());
        assertEquals(Decision.REJECTED,verify(ID,version,FILE,FILE,OK));
        assertEquals("BackupIdentity[REDACTED]",ID.toString());
        assertEquals("BackupStorage[REDACTED]",FILE.toString());
    }
}
