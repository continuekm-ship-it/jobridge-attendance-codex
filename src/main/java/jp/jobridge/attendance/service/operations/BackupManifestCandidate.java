package jp.jobridge.attendance.service.operations;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.Identity;

/** Candidate canonical AAD only, not a persisted manifest or a production format.
 * Expected Identity must be independently obtained and trusted by a future adapter.
 * The existing BackupVerificationPolicy remains the final evidence combination. */
final class BackupManifestCandidate {
    static final String FORMAT="CRYPTO01-AES256-GCM-V1";
    private static final byte[] DOMAIN="JOBRIDGE-BACKUP-CANDIDATE-V1".getBytes(StandardCharsets.US_ASCII);
    private BackupManifestCandidate(){}
    private static boolean opaque(String s){return s!=null&&s.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");}
    private static boolean hash(String s){return s!=null&&s.matches("[0-9a-f]{64}");}
    private static boolean time(Instant t){
        try{return t!=null&&!t.isBefore(Instant.EPOCH)&&t.atOffset(ZoneOffset.UTC).getYear()<=9999;}
        catch(RuntimeException invalid){return false;}
    }
    static boolean valid(Identity i){
        return i!=null&&i.backupId()>0&&time(i.acquiredAt())&&
                ("MariaDB".equals(i.dbProduct())||"MySQL".equals(i.dbProduct()))&&
                opaque(i.dbVersion())&&opaque(i.schemaVersion())&&hash(i.jarSha256())&&hash(i.configurationSha256())&&
                FORMAT.equals(i.formatId())&&opaque(i.keyId());
    }
    static byte[] canonical(Identity i){
        if(!valid(i))throw new IllegalArgumentException("INVALID_MANIFEST_CANDIDATE");
        // Fixed field order, fixed-width numbers and explicit lengths. No delimiter collision,
        // locale, timezone, Java serialization, parser defaults or user-controlled file paths.
        try{
            var bytes=new ByteArrayOutputStream();
            try(var out=new DataOutputStream(bytes)){
                out.writeInt(DOMAIN.length);out.write(DOMAIN);
                out.writeLong(i.backupId());out.writeLong(i.acquiredAt().getEpochSecond());out.writeInt(i.acquiredAt().getNano());
                field(out,i.dbProduct());field(out,i.dbVersion());field(out,i.schemaVersion());
                field(out,i.jarSha256());field(out,i.configurationSha256());field(out,i.formatId());field(out,i.keyId());
            }
            return bytes.toByteArray();
        }catch(IOException impossible){throw new IllegalStateException("MANIFEST_ENCODING_FAILED");}
    }
    private static void field(DataOutputStream out,String value)throws IOException{
        byte[] b=value.getBytes(StandardCharsets.US_ASCII);out.writeInt(b.length);out.write(b);
    }
}
