package jp.jobridge.attendance.repository;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Status;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;

/** DB-free contract only: no SQL, bean, connection, attendance mutation or deletion. */
public interface ScheduleRepository {
    record Read(Status status, Snapshot snapshot) {
        public Read {
            if (!Set.of(Status.READY,Status.NOT_FOUND,Status.DENIED,Status.UNAVAILABLE,Status.INTERNAL_ERROR).contains(status)
                    || ((status==Status.READY)!=(snapshot!=null && snapshot.user()!=null))
                    || (status!=Status.READY && snapshot!=null)) throw new IllegalArgumentException("INVALID_SCHEDULE_READ");
        }
        @Override public String toString(){return "ScheduleRead["+status+"]";}
    }
    record WriteResult(Status status, Long scheduleId, Long version) {
        public WriteResult {
            Objects.requireNonNull(status);
            boolean success=status==Status.CREATED||status==Status.UPDATED||status==Status.UNCHANGED;
            if (!Set.of(Status.CREATED,Status.UPDATED,Status.UNCHANGED,Status.DENIED,Status.NOT_FOUND,
                    Status.CONFLICT,Status.RECONFIRM_REQUIRED,Status.NOT_STARTED,Status.ROLLED_BACK,
                    Status.COMMIT_UNKNOWN,Status.COMMITTED_UNSAFE,Status.PAST_DATE,Status.READ_ONLY,
                    Status.OUTSIDE_ENROLLMENT,Status.INCONSISTENT_STATE,Status.CLOCK_REGRESSION,
                    Status.VERSION_OVERFLOW,Status.TOKEN_REJECTED,Status.COPY_UNAVAILABLE,Status.INVALID_INPUT).contains(status)
                    || (success?(scheduleId==null||scheduleId<=0||version==null||version<=0):(scheduleId!=null||version!=null)))
                throw new IllegalArgumentException("INVALID_SCHEDULE_WRITE");
        }
        public static WriteResult of(Status s){return new WriteResult(s,null,null);}
        @Override public String toString(){return "ScheduleWrite["+status+"]";}
    }
    record Gate(Status status, Plan plan) {
        public Gate {if(status==null || ((status==Status.READY)!=(plan!=null && plan.planned()))
                || (status!=Status.READY&&plan!=null))throw new IllegalArgumentException("INVALID_SCHEDULE_GATE");}
        public static Gate reject(Status s){return new Gate(s,null);}
        @Override public String toString(){return "ScheduleGate["+status+"]";}
    }
    /** Internal synchronous single-use callback. No DB reads by the callback. */
    @FunctionalInterface interface WriteGuard { Gate recheck(Snapshot lockedLatest, Instant operationTime); }
    /** Reauthorize staff and read the complete consistent user/history/schedule/attendance snapshot.
     * Not found, unavailable and inconsistent are not an empty schedule. No locks retained on return. */
    Read read(StaffPrincipal actor,long userId,Instant requested);
    /** In one short RR transaction: reauthorize locked staff, lock common user, then latest schedules/attendance.
     * Read latest state, acquire one operation time after locks, call guard exactly once synchronously before ANY
     * business write/success audit. Refusal => no business write/success audit. Use returned plan only, not stale input.
     * INSERT no upsert; UPDATE id/user/version/date immutable; affected count 1. UNCHANGED only success audit.
     * Store before/after times, target, actor, operation time and result in existing audit in same transaction.
     * Never mutate attendance/history/user or delete schedules. Audit failure => rollback all. Return success only
     * after commit and safe closure confirmed. Recheck refusal or rollback certain only => definite result.
     * Exceptions or uncertain commit/rollback => unknown. No automatic retry in this candidate contract.
     * Actual lock order, audit codes, connection safety and concurrency require separate DB approval and IT. */
    WriteResult change(StaffPrincipal actor, Command command, Instant requested, String sourceAddress, WriteGuard guard);
}
