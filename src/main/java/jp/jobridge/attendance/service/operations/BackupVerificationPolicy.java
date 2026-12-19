package jp.jobridge.attendance.service.operations;

import java.time.Instant;

/** OPS-D04/08: evidence matching only. No dump, key, crypto, FS, DB or manifest parser.
 * Trusted authenticated inner metadata and observed outer hash/size are separate evidence.
 * This decision is only a candidate for storage verification, not isolated restoration. */
public final class BackupVerificationPolicy {
    public enum Decision { MATCHED_STORAGE_EVIDENCE, REJECTED }
    public record Identity(long backupId, Instant acquiredAt, String dbProduct, String dbVersion,
                           String schemaVersion, String jarSha256, String configurationSha256, String formatId, String keyId) {
        @Override public String toString() { return "BackupIdentity[REDACTED]"; }
    }
    public record Storage(long bytes, String sha256) {
        @Override public String toString() { return "BackupStorage[REDACTED]"; }
    }
    public record Evidence(boolean dumpCompleted, boolean authenticatedInner, boolean trustedOuter,
                           boolean historyReconciled, boolean atomicFileConfirmed, boolean noPlaintext) {}
    public static Decision verify(Identity expected, Identity observed, Storage expectedStorage,
                                  Storage observedStorage, Evidence evidence) {
        if (!valid(expected) || !valid(observed) || !expected.equals(observed)
                || !valid(expectedStorage) || !valid(observedStorage) || !expectedStorage.equals(observedStorage)
                || evidence == null || !evidence.dumpCompleted() || !evidence.authenticatedInner()
                || !evidence.trustedOuter() || !evidence.historyReconciled()
                || !evidence.atomicFileConfirmed() || !evidence.noPlaintext()) return Decision.REJECTED;
        return Decision.MATCHED_STORAGE_EVIDENCE;
    }
    private static boolean valid(Identity value) {
        return value != null && value.backupId() > 0 && value.acquiredAt() != null
                && !value.acquiredAt().isBefore(Instant.EPOCH)
                && ("MariaDB".equals(value.dbProduct()) || "MySQL".equals(value.dbProduct()))
                && opaqueMetadata(value.dbVersion()) && opaqueMetadata(value.schemaVersion())
                && hash(value.jarSha256()) && hash(value.configurationSha256())
                && opaqueMetadata(value.formatId()) && opaqueMetadata(value.keyId());
    }
    private static boolean valid(Storage value) { return value != null && value.bytes() > 0 && hash(value.sha256()); }
    private static boolean hash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }
    private static boolean opaqueMetadata(String value) {
        // Technical bounded syntax candidate. No values are logged or put into file paths.
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    }
}
