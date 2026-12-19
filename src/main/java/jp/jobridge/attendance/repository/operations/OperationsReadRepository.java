package jp.jobridge.attendance.repository.operations;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.Actor;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy.Result;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;

/** Read-only adapter contract. No concrete implementation, DB activation, or default data.
 * Each read must establish current actor/permission and a consistent authorized snapshot.
 * No raw details, arbitrary strings, paths, hashes, tokens or credentials cross this contract. */
public interface OperationsReadRepository {
    int LIMIT = 100;
    ZoneId JST = ZoneId.of("Asia/Tokyo");
    static String displayJst(Instant instant) {
        return instant==null?"—":DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss.SSS",java.util.Locale.ROOT)
                .withZone(JST).format(instant);
    }
    enum State { READY, DENIED, UNAVAILABLE }
    enum AuditKind { AUTHENTICATION, STAFF, USER, SCHEDULE, ATTENDANCE, TERMINAL, QR, SETTINGS, BACKUP, RECOVERY, SYSTEM, OTHER_REDACTED }
    enum Mode { AUTO, MANUAL }
    enum HistoryResult { RUNNING, SUCCESS, FAILURE, UNKNOWN }

    record Read<T>(State state, T data) {
        public Read {
            if (state == null || (state == State.READY) != (data != null))
                throw new IllegalArgumentException("INVALID_OPERATION_READ");
        }
        @Override public String toString(){return "OperationsRead["+state+"]";}
    }
    /** No persisted key name/default, no secret setting. trustedAt is independently established
     * by the approved clock/safety adapter; null means change cannot be offered. */
    record Setting(boolean soundEnabled, long version, Instant trustedAt) {
        @Override public String toString(){return "OperationSetting[REDACTED]";}
    }
    record AuditQuery(LocalDate from, LocalDate through, AuditKind kind, Result result) {
        public AuditQuery {
            if(from==null || through==null || from.isAfter(through)
                    || from.getYear()<1970 || through.getYear()>9999)
                throw new IllegalArgumentException("INVALID_OPERATION_LOG_QUERY");
        }
    }
    /** Existing historical vocabulary must be mapped explicitly to fixed categories by adapter.
     * Unknown codes map to OTHER_REDACTED, never to raw text. Target ID is numeric or absent. */
    record AuditRow(long id, Instant at, Actor actor, AuditKind kind, Result result, Long targetId) {
        public String atJst(){return displayJst(at);}
        @Override public String toString(){return "AuditRow[REDACTED]";}
    }
    record AuditPage(List<AuditRow> rows, boolean more) {
        public AuditPage { rows=List.copyOf(rows); }
        @Override public String toString(){return "AuditPage[REDACTED]";}
    }
    /** SUCCESS is a stored history value, not proof of restore or of a recoverable generation.
     * UNKNOWN is presentation-only, never a new persisted enum. */
    record BackupRow(long id, Mode mode, Long staffId, Instant startedAt, Instant finishedAt,
                     HistoryResult result, boolean storageVerified, boolean restoreVerified) {
        public String startedJst(){return displayJst(startedAt);}
        public String finishedJst(){return displayJst(finishedAt);}
        @Override public String toString(){return "BackupRow[REDACTED]";}
    }
    record BackupPage(List<BackupRow> rows, boolean more, StartupEvidence startup,
                      Instant verifiedRecoveryPoint, Instant incidentAt, Instant safeResumeAt,
                      boolean trustedMeasurement) {
        public BackupPage { rows=List.copyOf(rows); }
        @Override public String toString(){return "BackupPage[REDACTED]";}
    }
    Read<Setting> settings(StaffPrincipal actor, Instant requested);
    /** Descending (at,id), at most LIMIT rows; more indicates additional matching results. */
    Read<AuditPage> audit(StaffPrincipal actor, AuditQuery query, Instant requested);
    /** Descending (startedAt,id), at most LIMIT rows; no paths or file downloads. */
    Read<BackupPage> backups(StaffPrincipal actor, Instant requested);
}
