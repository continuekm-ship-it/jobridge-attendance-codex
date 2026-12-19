package jp.jobridge.attendance.repository;

import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.QrRequestIdService;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import jp.jobridge.attendance.repository.QrPunchRepository.*;

/**
 * Unwired trusted adapter contract, not an actual durable store. Each call uses a NEW tx,
 * locks terminal then guard (administrator staff lock first), invokes callback once,
 * never retries. A null callback result means no writes/rollback; exceptions rollback;
 * return UNKNOWN unless commit/rollback is positively known. A callback result is never
 * exposed before confirmed commit. Lock order and SQL require separate approval.
 * Adapter must bind the actual authenticated principal to each transaction (including staff
 * identity and admin reason, never user-supplied proof). Adapter must verify external epoch/high-water/restore isolation and authenticated
 * HTTP POST/CSRF outside caller control, at every locked snapshot. Missing rows deny.
 */
public interface QrGuardRepository {
    enum Stage { RESERVE, CLAIM, PUNCH, LOOKUP, ACK, RECONCILE }
    enum Audit { RESERVED, PROCESSING, RESULT_READY, ACKNOWLEDGED, ADMIN_RECONCILED }
    record Context(Terminal terminal, QrTerminalGuard guard, long now,
                   KeyMaterial key, StartupEvidence safety, boolean verifiedPostCsrf) {
        @Override public String toString() { return "QrGuardContext[REDACTED]"; }
    }
    record Completion<T>(Outcome outcome, T value) {
        public Completion {
            if (outcome == null || (outcome == Outcome.COMMITTED) != (value != null))
                throw new IllegalArgumentException("INVALID_COMPLETION");
        }
        @Override public String toString() { return "QrGuardCompletion[" + outcome + "]"; }
    }
    /** Actual immutable result row and request identity. No token persisted. */
    record FinalRow(long terminalId, long terminalVersion, String requestId, String fingerprint,
                    QrPunchResult result) {
        public FinalRow {
            if (terminalId<=0 || terminalVersion<=0 || result==null || !Terminal.validHash(fingerprint)
                    || !new QrRequestIdService().validateFormat(requestId))
                throw new IllegalArgumentException("INVALID_FINAL_ROW");
        }
        @Override public String toString() { return "QrFinalRow[REDACTED]"; }
    }
    /** Produced ONLY by trusted admin adapter under locks, never request parameters.
     * Absence of a result alone is not reconciliation. Restore remains externally isolated. */
    record Reconciliation(long staffId, long guardVersion, boolean authorized,
            boolean workerDrainedAndFenced, boolean requestResolved, boolean attendanceChecked,
            boolean scanChecked, boolean auditChecked, boolean reasonRecorded) {
        public boolean complete(long version) {
            return staffId > 0 && guardVersion == version && authorized && workerDrainedAndFenced
                    && requestResolved && attendanceChecked && scanChecked && auditChecked && reasonRecorded;
        }
    }
    @FunctionalInterface interface Work<T> { T run(Transaction tx); }
    <T> Completion<T> transact(long terminalId, Stage stage, Work<T> work);
    interface Transaction {
        /** Latest locked state/time, re-read after additional locks for TX-B. */
        Context context();
        /** Compare all expected row fields, increment version exactly once; audit same tx. */
        void transition(QrTerminalGuard expected, QrTerminalGuard next, Audit audit);
        /** Acquire remaining existing locks in approved order, recheck absence of existing request.
         * Use existing QR credential/user/schedule/attendance policies and QrPunchService.plan.
         * After locks acquire trusted time once for plan and its final context snapshot; if freshness
         * is lost before write, reject/rollback. No stale plan substitution.
         * No writes here; null/exception on unknown, duplicate, unsafe or unsupported outcome.
         * Raw QR is transient only. Invalid-QR result without Plan needs separate integration.
         */
        Bundle preparePunch(Fence fence, String rawQr);
        /** Atomic existing Bundle + result guard + audit. Never partial success;
         * actual generated id/plan must match saved rows, or rollback. */
        void savePunch(QrTerminalGuard expected, QrTerminalGuard next, Bundle bundle);
        /** Read only under locks; null for absent, exception on unavailable. */
        FinalRow findFinal(String requestId);
        /** Explicit admin action only, with reason and actual reconciliation evidence. */
        Reconciliation reconciliation();
    }
}
