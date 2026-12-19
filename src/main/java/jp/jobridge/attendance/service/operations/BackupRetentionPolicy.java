package jp.jobridge.attendance.service.operations;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Candidate selection only (OPS-D02/D04). No deletion API, disk access, or integrity proof.
 * Inputs must be authenticated, recently reconciled evidence, not raw DB SUCCESS or SHA alone. */
public final class BackupRetentionPolicy {
    public static final Duration MINIMUM = Duration.ofDays(30);
    public record Generation(long id, Instant acquiredAt, Instant finishedAt, boolean storedVerified,
                             boolean isolatedRestoreVerified, boolean inUse) {
        @Override public String toString() { return "BackupGeneration[REDACTED]"; }
    }
    public record Evidence(boolean completeInventory, boolean trustedClock, boolean newBackupVerified,
                           boolean noUnresolvedOperation, boolean retentionPolicyApproved) {}
    public record Assessment(Set<Long> candidates, boolean blocked) {
        public Assessment { candidates=Set.copyOf(candidates); }
    }
    private static Assessment blocked() { return new Assessment(Set.of(), true); }
    public Assessment evaluate(List<Generation> entries, long newId, Instant now, Evidence evidence) {
        if (entries == null || now == null || now.isBefore(Instant.EPOCH) || evidence == null
                || !evidence.completeInventory() || !evidence.trustedClock() || !evidence.newBackupVerified()
                || !evidence.noUnresolvedOperation() || !evidence.retentionPolicyApproved()) return blocked();
        var ids = new HashSet<Long>();
        Generation newest = null;
        for (Generation g : entries) {
            if (g == null || g.id() <= 0 || !ids.add(g.id()) || g.acquiredAt() == null || g.finishedAt() == null
                    || g.acquiredAt().isBefore(Instant.EPOCH) || g.finishedAt().isBefore(g.acquiredAt())
                    || g.finishedAt().isAfter(now) || (!g.storedVerified() && g.isolatedRestoreVerified()))
                return blocked();
            if (g.id() == newId) newest=g;
        }
        if (newest == null || !newest.storedVerified() || !newest.isolatedRestoreVerified() || newest.inUse())
            return blocked();
        for (Generation g : entries)
            if (g.storedVerified() && g.acquiredAt().isAfter(newest.acquiredAt())) return blocked();
        var eligible = new HashSet<Long>();
        for (Generation g : entries) {
            // Preserve ALL ties for the most recent recovery point; retain unverified and in-use.
            if (g.id() != newest.id() && g.acquiredAt().isBefore(newest.acquiredAt())
                    && g.storedVerified() && g.isolatedRestoreVerified() && !g.inUse()
                    && Duration.between(g.finishedAt(),now).compareTo(MINIMUM) >= 0) eligible.add(g.id());
        }
        return new Assessment(eligible,false);
    }
}
