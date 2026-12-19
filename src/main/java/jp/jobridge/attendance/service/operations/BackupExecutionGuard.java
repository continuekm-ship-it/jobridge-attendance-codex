package jp.jobridge.attendance.service.operations;

import jp.jobridge.attendance.security.ActorType;
import jp.jobridge.attendance.security.AuthorizationPolicy;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.StaffPrincipal;

/** Process-local exclusion candidate. No scheduler, DB, file, or persistent lease.
 * A trusted external reconciliation/lock is mandatory before any real backup.
 * A lease is not an authorization to run a dump. Unknown completion blocks this instance. */
public final class BackupExecutionGuard {
    public enum Request { AUTO, MANUAL }
    public enum ExternalState { CONFIRMED_IDLE, RUNNING, UNKNOWN, MAINTENANCE }
    public enum Decision { ACQUIRED, DENIED, BUSY, BLOCKED }
    public enum Completion { CONFIRMED_SUCCESS, CONFIRMED_FAILURE, UNKNOWN }
    public static final class Lease {
        private Lease() {}
        @Override public String toString() { return "BackupLease[REDACTED]"; }
    }
    public record Admission(Decision decision, Lease lease) {
        public Admission {
            if (decision == null || (decision == Decision.ACQUIRED) != (lease != null))
                throw new IllegalArgumentException("INVALID_ADMISSION");
        }
    }
    private Lease active;
    private boolean blocked;

    public synchronized Admission begin(Request request, StaffPrincipal actor, ExternalState externalState) {
        if (!allowed(request, actor)) return new Admission(Decision.DENIED, null);
        if (blocked) return new Admission(Decision.BLOCKED, null);
        if (active != null) return new Admission(Decision.BUSY, null);
        if (externalState != ExternalState.CONFIRMED_IDLE) {
            // Reconcile separately; do not recover automatically when old RUNNING is seen again.
            blocked = true;
            return new Admission(Decision.BLOCKED, null);
        }
        active = new Lease();
        return new Admission(Decision.ACQUIRED, active);
    }
    public synchronized boolean finish(Lease lease, Completion completion) {
        if (lease == null || lease != active) return false;
        active = null;
        if (completion == null || completion == Completion.UNKNOWN) {
            blocked = true;
            return false;
        }
        return true;
    }
    public synchronized boolean requiresReconciliation() { return blocked; }

    private static boolean allowed(Request request, StaffPrincipal actor) {
        if (request == Request.AUTO) return actor == null; // internal system caller only
        return request == Request.MANUAL && actor != null && actor.staffId() > 0
                && actor.authVersion() > 0 && new AuthorizationPolicy().isAllowed(
                    ActorType.STAFF,actor.role(),actor.mustChangePassword(),Permission.MANUAL_BACKUP);
    }
}
