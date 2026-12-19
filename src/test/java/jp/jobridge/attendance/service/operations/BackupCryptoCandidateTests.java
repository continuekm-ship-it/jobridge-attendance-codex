package jp.jobridge.attendance.service.operations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.spec.SecretKeySpec;
import jp.jobridge.attendance.service.operations.BackupCryptoCandidate.*;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Identity;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Storage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Fixed, public fictional test material ONLY; never operational key or nonce generation. */
class BackupCryptoCandidateTests {
    static final Instant AT=Instant.parse("2026-12-16T09:00:00.123456789Z");
    static final Identity ID=new Identity(42,AT,"MariaDB","11.8","V005","a".repeat(64),"b".repeat(64),BackupManifestCandidate.FORMAT,"fixture-key");
    static final byte[] DATA="fictional attendance fixture".getBytes(StandardCharsets.US_ASCII);
    static final String VECTOR="4a424301000102030405060708090a0beea250266992e198ae5833918966b0683502cbff9ffbe68ebbbe966e0f28128770ecc63e89b8611266846caf";
    static final String HASH="67cb414409d3607b3cf4f5d8cc1279ae9f269fcbedc0607c772ca70e13f3291b";
    static KeyMaterial key(){return new KeyMaterial(ID.keyId(),new SecretKeySpec(new byte[32],"AES"));}
    static KeyMaterial wrongKey(){
        byte[] fixture=new byte[32];fixture[0]=1;return new KeyMaterial(ID.keyId(),new SecretKeySpec(fixture,"AES"));
    }
    static byte[] iv(int testNumber){
        // Explicit fixture domain, not a nonce allocator. Distinct values for separate seal tests.
        return new byte[]{0,1,2,3,4,5,6,7,8,9,10,(byte)testNumber};
    }
    static IvClaim claim(int number){return new IvClaim(ID.keyId(),iv(number));}
    static byte[] vector(){return HexFormat.of().parseHex(VECTOR);}
    static Storage outer(byte[] b)throws Exception{return new Storage(b.length,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)));}
    static void rejected(Result<?> result){assertEquals(Status.REJECTED,result.status());assertNull(result.data());}
    static void unavailable(Result<?> result){assertEquals(Status.UNAVAILABLE,result.status());assertNull(result.data());}
    static Result<Opened> openVector(Identity expected,KeyMaterial key){return BackupCryptoCandidate.open(expected,key,new Storage(vector().length,HASH),vector());}

    @Test void imp08T29IndependentKnownVectorAndRoundTrip(){
        var r=BackupCryptoCandidate.seal(ID,key(),DATA,k->claim(11));
        assertEquals(Status.READY,r.status());assertEquals(VECTOR,HexFormat.of().formatHex(r.data().bytes()));
        assertEquals(HASH,r.data().storage().sha256());
        var opened=BackupCryptoCandidate.open(ID,key(),r.data().storage(),r.data().bytes());
        assertEquals(Status.READY,opened.status());
        try(var value=opened.data()){assertTrue(Arrays.equals(DATA,value.bytes()));}
    }
    @Test void binaryBytesAndMaximumBoundRoundTrip(){
        byte[] plain=new byte[BackupCryptoCandidate.MAX_PLAINTEXT];
        for(int i=0;i<plain.length;i++)plain[i]=(byte)i;
        var sealed=BackupCryptoCandidate.seal(ID,key(),plain,k->claim(12));
        assertEquals(Status.READY,sealed.status());
        var opened=BackupCryptoCandidate.open(ID,key(),sealed.data().storage(),sealed.data().bytes());
        assertEquals(Status.READY,opened.status());
        try(var value=opened.data()){assertTrue(Arrays.equals(plain,value.bytes()));}
    }
    @Test void imp08T30WrongKeySameIdAndMissingKeyRejected(){
        rejected(openVector(ID,wrongKey()));rejected(openVector(ID,null));
        rejected(openVector(ID,new KeyMaterial(ID.keyId(),null)));
        rejected(openVector(ID,new KeyMaterial("different-key",key().key())));
    }
    @Test void keyAlgorithmAndLengthMustMatchCandidate(){
        for(var k:List.of(new KeyMaterial(ID.keyId(),new SecretKeySpec(new byte[16],"AES")),
                new KeyMaterial(ID.keyId(),new SecretKeySpec(new byte[32],"HmacSHA256")))){
            rejected(openVector(ID,k));rejected(BackupCryptoCandidate.seal(ID,k,DATA,x->{throw new AssertionError("reservation called");}));
        }
    }
    @Test void missingReservationNeverDefaultsOrGeneratesIv(){
        unavailable(BackupCryptoCandidate.seal(ID,key(),DATA,null));
        unavailable(BackupCryptoCandidate.seal(ID,key(),DATA,k->null));
    }
    @Test void claimCannotBeConsumedTwice(){
        var c=claim(13);
        assertEquals(Status.READY,BackupCryptoCandidate.seal(ID,key(),DATA,k->c).status());
        unavailable(BackupCryptoCandidate.seal(ID,key(),DATA,k->c));
    }
    @Test void concurrentClaimConsumptionOnlyOneSeals()throws Exception{
        var c=claim(18);var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        Callable<Status> task=()->{start.await();return BackupCryptoCandidate.seal(ID,key(),DATA,k->c).status();};
        try{
            var one=pool.submit(task);var two=pool.submit(task);start.countDown();
            var a=one.get(5,TimeUnit.SECONDS);var b=two.get(5,TimeUnit.SECONDS);
            assertEquals(1,(a==Status.READY?1:0)+(b==Status.READY?1:0));
            assertEquals(1,(a==Status.UNAVAILABLE?1:0)+(b==Status.UNAVAILABLE?1:0));
        }finally{pool.shutdownNow();}
    }
    @Test void malformedOrWrongKeyIvClaimIsBurned(){
        var wrong=new IvClaim("other-key",iv(14));unavailable(BackupCryptoCandidate.seal(ID,key(),DATA,k->wrong));assertNull(wrong.consume("other-key"));
        unavailable(BackupCryptoCandidate.seal(ID,key(),DATA,k->new IvClaim(ID.keyId(),new byte[11])));
        unavailable(BackupCryptoCandidate.seal(ID,key(),DATA,k->new IvClaim(ID.keyId(),null)));
    }
    @Test void reservationExceptionIsRedactedAndNotRetried(){
        int[] count={0};
        var r=BackupCryptoCandidate.seal(ID,key(),DATA,k->{count[0]++;throw new IllegalStateException("synthetic sensitive material");});
        unavailable(r);assertEquals(1,count[0]);assertFalse(r.toString().contains("sensitive"));
    }
    @Test void imp08T31CiphertextTamperWithRecomputedOuterHashFailsTag()throws Exception{
        byte[] bad=vector();bad[20]^=1;rejected(BackupCryptoCandidate.open(ID,key(),outer(bad),bad));
    }
    @Test void imp08T31TagTamperWithRecomputedOuterHashFails()throws Exception{
        byte[] bad=vector();bad[bad.length-1]^=1;rejected(BackupCryptoCandidate.open(ID,key(),outer(bad),bad));
    }
    @Test void ivTamperWithRecomputedOuterHashFails()throws Exception{
        byte[] bad=vector();bad[5]^=1;rejected(BackupCryptoCandidate.open(ID,key(),outer(bad),bad));
    }
    @Test void imp08T32HashAndSizeMismatchNoPlaintext(){
        byte[] data=vector();rejected(BackupCryptoCandidate.open(ID,key(),new Storage(data.length,"f".repeat(64)),data));
        rejected(BackupCryptoCandidate.open(ID,key(),new Storage(data.length+1,HASH),data));
        rejected(BackupCryptoCandidate.open(ID,key(),null,data));
        rejected(BackupCryptoCandidate.open(ID,key(),new Storage(data.length,HASH.toUpperCase(Locale.ROOT)),data));
    }
    @Test void badFormatPrefixTruncationAndExtraBytesRejected()throws Exception{
        byte[] bad=vector();bad[3]=2;rejected(BackupCryptoCandidate.open(ID,key(),outer(bad),bad));
        for(int n:new int[]{0,1,32,vector().length-1,vector().length+1}){
            byte[] b=Arrays.copyOf(vector(),n);rejected(BackupCryptoCandidate.open(ID,key(),outer(b),b));
        }
    }
    @Test void invalidPlaintextBoundsDoNotReserve(){
        for(byte[] p:new byte[][]{null,new byte[0],new byte[BackupCryptoCandidate.MAX_PLAINTEXT+1]})
            rejected(BackupCryptoCandidate.seal(ID,key(),p,k->{throw new AssertionError("reservation called");}));
    }
    @Test void oversizedEnvelopeRejectedWithoutDecrypt()throws Exception{
        byte[] huge=new byte[BackupCryptoCandidate.MAX_PLAINTEXT+33];
        rejected(BackupCryptoCandidate.open(ID,key(),outer(huge),huge));
    }
    @Test void sealedAndOpenedArraysAreDefensiveAndCloseDisablesRead(){
        var sealed=BackupCryptoCandidate.seal(ID,key(),DATA,k->claim(15));assertEquals(Status.READY,sealed.status());
        byte[] b=sealed.data().bytes();b[0]^=1;
        assertFalse(Arrays.equals(b,sealed.data().bytes()));
        var r=BackupCryptoCandidate.open(ID,key(),sealed.data().storage(),sealed.data().bytes());
        assertEquals(Status.READY,r.status());var o=r.data();
        byte[] copy=o.bytes();copy[0]^=1;assertTrue(Arrays.equals(DATA,o.bytes()));
        o.close();o.close();assertNull(o.bytes());
    }
    @Test void plaintextSnapshotBeforeReservationAndNoMutationOfCaller(){
        byte[] original=DATA.clone();
        var r=BackupCryptoCandidate.seal(ID,key(),original,k->{original[0]^=1;return claim(16);});
        assertEquals(Status.READY,r.status());var opened=BackupCryptoCandidate.open(ID,key(),r.data().storage(),r.data().bytes());
        assertEquals(Status.READY,opened.status());try(var value=opened.data()){assertTrue(Arrays.equals(DATA,value.bytes()));}
        assertFalse(Arrays.equals(DATA,original));
    }
    @Test void keyIvResultAndPayloadDoNotPrintSensitiveFields(){
        assertFalse(key().toString().contains(ID.keyId()));assertFalse(claim(17).toString().contains(ID.keyId()));
        var s=BackupCryptoCandidate.seal(ID,key(),DATA,k->claim(17));assertEquals(Status.READY,s.status());
        assertFalse(s.data().toString().contains(s.data().storage().sha256()));
        var o=BackupCryptoCandidate.open(ID,key(),s.data().storage(),s.data().bytes());assertEquals(Status.READY,o.status());
        try(var value=o.data()){assertFalse(value.toString().contains("fictional"));}
    }
}
