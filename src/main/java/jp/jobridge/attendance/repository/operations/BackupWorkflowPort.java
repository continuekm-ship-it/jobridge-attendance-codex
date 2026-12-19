package jp.jobridge.attendance.repository.operations;

import java.time.Instant;
import java.time.LocalDate;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.operations.BackupExecutionGuard.*;
import jp.jobridge.attendance.service.operations.BackupVerificationPolicy.*;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;

/** Candidate contract only. No concrete adapter, SQL, process, file or Spring registration.
 * Real adapter must be separately approved. It must enforce durable admission across
 * hosts, transactions, restart and maintenance, not trust the process-local lease.
 * A call returning unknown or throwing must not be retried automatically. */
public interface BackupWorkflowPort {
    record Target(String product,String version,String schema,String jarHash,String configurationHash,
                  String formatId,String keyId) {
        @Override public String toString(){return "BackupTarget[REDACTED]";}
    }
    record RequestContext(Request mode,StaffPrincipal actor,LocalDate dueDay,Instant requestedAt) {
        @Override public String toString(){return "BackupRequest[REDACTED]";}
    }
    record Preflight(ExternalState state,StartupEvidence startup,Target target,
                     boolean approvedExecution,boolean trustedClock,boolean autoDue,
                     boolean storageApproved,boolean capacityConfirmed) {}
    enum AdmissionState { ACQUIRED, BUSY, NOT_DUE, DENIED, BLOCKED, UNKNOWN }
    /** ACQUIRED means the RUNNING history and exclusive, version-bound admission
     * have durably committed, including manual actor revalidation or auto day dedup.
     * ID is scoped to the adapter's durable admission, never a file name or secret. */
    record Admission(AdmissionState state,long backupId,Target target,Instant startedAt) {
        @Override public String toString(){return "BackupAdmission["+state+"]";}
    }
    enum CaptureState { COMPLETE, FAILED, UNKNOWN }
    /** COMPLETE is evidence of a prepared authenticated generation, not final history.
     * FAILED is definite only if no unresolved artifacts and previous generations preserved.
     * A real adapter must independently enforce target/version, safety state, path,
     * confidentiality, old-generation preservation and no DDL during capture. */
    record Capture(CaptureState state,Identity expected,Identity observed,Storage expectedStorage,
                   Storage observedStorage,boolean dumpCompleted,boolean authenticatedInner,
                   boolean trustedOuter,boolean atomicFileConfirmed,boolean noPlaintext,
                   boolean originalsPreserved,boolean noUnresolvedArtifacts) {
        @Override public String toString(){return "BackupCapture["+state+"]";}
    }
    enum FinishKind { SUCCESS, FAILURE }
    /** Confirmed means matching admitted ID, outcome, audit and history committed
     * together; final file and DB are NOT asserted to be one atomic resource.
     * On mismatch or uncertainty preserve the files and require reconciliation. */
    record Receipt(long backupId,FinishKind outcome,boolean historyCommitted,
                   OperationAuditPolicy.Confirmation audit,Identity identity,Storage storage) {
        @Override public String toString(){return "BackupReceipt[REDACTED]";}
    }
    Preflight inspect(RequestContext request);
    Admission admit(RequestContext request,Preflight expected);
    Capture capture(Admission admission);
    Receipt finish(Admission admission,FinishKind outcome,Capture capture,OperationAuditPolicy.Event event);
}
