package jp.jobridge.attendance.service.operations;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Identity;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Storage;

/** Package-private, bounded in-memory technical candidate ONLY. No Spring bean,
 * production call site, default key, key/IV generator, file I/O or recovery API.
 * Oracle JDK Cipher requires different IVs for encryption under the same key.
 * Any future real use needs independently approved durable uniqueness across
 * processes, restarts, restored state/key aliases, and an actual key provider.
 * This candidate cannot prove any of those conditions. */
final class BackupCryptoCandidate {
    static final int MAX_PLAINTEXT=1024*1024;
    static final int IV_BYTES=12,TAG_BYTES=16;
    private static final byte[] PREFIX={'J','B','C',1};
    private static final int OVERHEAD=PREFIX.length+IV_BYTES+TAG_BYTES;
    enum Status { READY, REJECTED, UNAVAILABLE }
    // No default key. Only explicitly supplied external AES-256 material.
    record KeyMaterial(String keyId,SecretKeySpec key){
        @Override public String toString(){return "BackupKeyMaterial[REDACTED]";}
    }
    /** The port MUST durably and uniquely reserve against actual key material, not
     * merely a display alias, BEFORE returning a claim. No concrete implementation.
     * One-shot use here only prevents reuse of this exact claim within this JVM. */
    interface ReservedIvSource { IvClaim reserve(KeyMaterial key); }
    static final class IvClaim {
        private final String keyId;private final byte[] iv;private final AtomicBoolean consumed=new AtomicBoolean();
        IvClaim(String keyId,byte[] iv){this.keyId=keyId;this.iv=iv==null?null:iv.clone();}
        byte[] consume(String expected){
            if(!consumed.compareAndSet(false,true))return null;
            return expected!=null&&expected.equals(keyId)&&iv!=null&&iv.length==IV_BYTES?iv.clone():null;
        }
        @Override public String toString(){return "BackupIvClaim[REDACTED]";}
    }
    static final class Sealed {
        private final byte[] bytes;private final Storage storage;
        private Sealed(byte[] bytes,Storage storage){this.bytes=bytes.clone();this.storage=storage;}
        byte[] bytes(){return bytes.clone();}
        Storage storage(){return storage;}
        @Override public String toString(){return "BackupSealedCandidate[REDACTED]";}
    }
    static final class Opened implements AutoCloseable{
        private byte[] plain;
        private Opened(byte[] own){plain=own;}
        /** No release before tag and outer evidence match. Caller owns and must clear its copy.
         * Clearing arrays is best effort only, not guaranteed JVM/provider erasure. */
        synchronized byte[] bytes(){return plain==null?null:plain.clone();}
        @Override public synchronized void close(){if(plain!=null){Arrays.fill(plain,(byte)0);plain=null;}}
        @Override public String toString(){return "BackupOpenedCandidate[REDACTED]";}
    }
    record Result<T>(Status status,T data){
        Result{if(status==null||(status==Status.READY)!=(data!=null))throw new IllegalArgumentException("INVALID_CRYPTO_RESULT");}
        @Override public String toString(){return "BackupCryptoResult["+status+"]";}
    }
    private static <T> Result<T> reject(){return new Result<>(Status.REJECTED,null);}
    private static <T> Result<T> unavailable(){return new Result<>(Status.UNAVAILABLE,null);}
    private static boolean keyMatches(Identity identity,KeyMaterial material){
        if(!BackupManifestCandidate.valid(identity)||material==null||!identity.keyId().equals(material.keyId())
                ||material.key()==null||material.key().getClass()!=SecretKeySpec.class
                ||!"AES".equals(material.key().getAlgorithm()))return false;
        byte[] encoded=material.key().getEncoded();
        try{return encoded!=null&&encoded.length==32;}
        finally{if(encoded!=null)Arrays.fill(encoded,(byte)0);}
    }
    static Result<Sealed> seal(Identity identity,KeyMaterial material,byte[] plain,ReservedIvSource reserved){
        if(plain==null||plain.length==0||plain.length>MAX_PLAINTEXT||!keyMatches(identity,material))return reject();
        if(reserved==null)return unavailable();
        byte[] own=null;
        try{
            // Consume once before any encryption; never retry or release a claim on failure.
            own=plain.clone();
            var claim=reserved.reserve(material);
            byte[] iv=claim==null?null:claim.consume(identity.keyId());
            if(iv==null)return unavailable();
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,material.key(),new GCMParameterSpec(128,iv));
            cipher.updateAAD(BackupManifestCandidate.canonical(identity));
            byte[] encrypted=cipher.doFinal(own);
            if(encrypted.length!=own.length+TAG_BYTES)return unavailable();
            byte[] envelope=new byte[PREFIX.length+IV_BYTES+encrypted.length];
            System.arraycopy(PREFIX,0,envelope,0,PREFIX.length);
            System.arraycopy(iv,0,envelope,PREFIX.length,IV_BYTES);
            System.arraycopy(encrypted,0,envelope,PREFIX.length+IV_BYTES,encrypted.length);
            return new Result<>(Status.READY,new Sealed(envelope,storage(envelope)));
        }catch(GeneralSecurityException|RuntimeException failure){return unavailable();}
        finally{if(own!=null)Arrays.fill(own,(byte)0);}
    }
    /** Expected identity, key and outer size/hash must be trusted independently
     * of the provided envelope. SHA alone does not authenticate it.
     * No plaintext returned for wrong key, wrong metadata, corruption or bad tag. */
    static Result<Opened> open(Identity identity,KeyMaterial material,Storage expected,byte[] envelope){
        if(!keyMatches(identity,material)||expected==null||expected.bytes()<=OVERHEAD||
                expected.bytes()>MAX_PLAINTEXT+OVERHEAD||expected.sha256()==null||
                !expected.sha256().matches("[0-9a-f]{64}")||envelope==null||
                envelope.length<=OVERHEAD||envelope.length>MAX_PLAINTEXT+OVERHEAD||expected.bytes()!=envelope.length)return reject();
        byte[] own=envelope.clone(),plain=null;
        try{
            if(!expected.equals(storage(own)))return reject();
            for(int i=0;i<PREFIX.length;i++)if(own[i]!=PREFIX[i])return reject();
            byte[] iv=Arrays.copyOfRange(own,PREFIX.length,PREFIX.length+IV_BYTES);
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,material.key(),new GCMParameterSpec(128,iv));
            cipher.updateAAD(BackupManifestCandidate.canonical(identity));
            // Single doFinal; no unverified partial output.
            plain=cipher.doFinal(own,PREFIX.length+IV_BYTES,own.length-PREFIX.length-IV_BYTES);
            if(plain.length!=own.length-OVERHEAD||plain.length==0||plain.length>MAX_PLAINTEXT)return reject();
            var opened=new Opened(plain);plain=null;
            return new Result<>(Status.READY,opened);
        }catch(GeneralSecurityException|RuntimeException failure){return reject();}
        finally{if(plain!=null)Arrays.fill(plain,(byte)0);}
    }
    /** Outer evidence only; must not be confused with an authenticated tag. */
    private static Storage storage(byte[] envelope)throws GeneralSecurityException{
        return new Storage(envelope.length,HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(envelope)));
    }
}
