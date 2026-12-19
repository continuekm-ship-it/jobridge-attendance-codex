package jp.jobridge.attendance.service.operations;

import java.time.Duration;
import java.time.Instant;

/** Pure fail-closed gate (OPS-D04/D05/D06/D08). Does not read/write external state,
 * authorize a live request, change clock/credentials, restore data or change readiness. */
public final class RecoverySafetyPolicy {
    public enum State { NORMAL, MAINTENANCE, RESTORE_IN_PROGRESS, RECOVERY_REQUIRED }
    public enum Assessment { WITHIN_TARGET, EXCEEDED, UNKNOWN }
    public enum PaperEvidence { CONFIRMED_MATCH, CONFIRMED_MISSING, CONFIRMED_DIFFERENCE, UNKNOWN }
    public enum PaperAction { NO_REGISTER, MANUAL_REVIEW_FOR_ENTRY, EXISTING_CORRECTION_REVIEW, HOLD }
    public record StartupEvidence(State state, boolean verifiedExternalState, boolean trustedClock,
                                  boolean correctDatabase, boolean schemaVerified, boolean currentKey,
                                  boolean noUnresolvedWork, boolean exclusiveHost, boolean cleanOrReconciled) {}
    public record RecoveryEvidence(boolean verifiedExternalState, boolean preRestorePreserved,
                                   boolean authenticatedGeneration, boolean isolatedRestoreVerified,
                                   boolean businessIntegrity, boolean oldSessionsInvalidated,
                                   boolean staffCredentialsReconciled, boolean terminalCredentialsReissued,
                                   boolean userQrReconciled, boolean signingEpochReplaced,
                                   boolean qrRequestsReconciled, boolean paperReconciled,
                                   boolean excelReconciledOrNotApplicable, boolean trustedClock,
                                   boolean postRecoveryPlanVerified) {}
    public static boolean normalOperationCandidate(StartupEvidence e) {
        return e != null && e.state() == State.NORMAL && e.verifiedExternalState() && e.trustedClock()
                && e.correctDatabase() && e.schemaVerified() && e.currentKey() && e.noUnresolvedWork()
                && e.exclusiveHost() && e.cleanOrReconciled();
    }
    /** Eligibility to ask administrator, never a state transition or authorization to resume. */
    public static boolean eligibleForAdministratorReview(State state, RecoveryEvidence e) {
        return state == State.RECOVERY_REQUIRED && e != null && e.verifiedExternalState()
                && e.preRestorePreserved() && e.authenticatedGeneration() && e.isolatedRestoreVerified()
                && e.businessIntegrity() && e.oldSessionsInvalidated() && e.staffCredentialsReconciled()
                && e.terminalCredentialsReissued() && e.userQrReconciled() && e.signingEpochReplaced()
                && e.qrRequestsReconciled() && e.paperReconciled()
                && e.excelReconciledOrNotApplicable() && e.trustedClock() && e.postRecoveryPlanVerified();
    }
    public static Assessment rpo(Instant incidentAt, Instant verifiedRecoveryPoint, boolean trustedEvidence) {
        return age(verifiedRecoveryPoint,incidentAt,trustedEvidence,Duration.ofHours(24));
    }
    public static Assessment rto(Instant incidentAt, Instant safeResumeAt, boolean trustedEvidence) {
        return age(incidentAt,safeResumeAt,trustedEvidence,Duration.ofHours(4));
    }
    private static Assessment age(Instant from, Instant to, boolean trusted, Duration maximum) {
        if (!trusted || from == null || to == null || from.isBefore(Instant.EPOCH) || to.isBefore(from))
            return Assessment.UNKNOWN;
        return Duration.between(from,to).compareTo(maximum) <= 0 ? Assessment.WITHIN_TARGET : Assessment.EXCEEDED;
    }
    public static PaperAction paper(PaperEvidence evidence) {
        if (evidence == null) return PaperAction.HOLD;
        return switch (evidence) {
            case CONFIRMED_MATCH -> PaperAction.NO_REGISTER;
            case CONFIRMED_MISSING -> PaperAction.MANUAL_REVIEW_FOR_ENTRY;
            case CONFIRMED_DIFFERENCE -> PaperAction.EXISTING_CORRECTION_REVIEW;
            case UNKNOWN -> PaperAction.HOLD;
        };
    }
}
