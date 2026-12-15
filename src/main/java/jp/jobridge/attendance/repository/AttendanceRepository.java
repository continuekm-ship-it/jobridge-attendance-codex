package jp.jobridge.attendance.repository;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import jp.jobridge.attendance.dto.AttendanceManagementResult.*;
import jp.jobridge.attendance.model.Attendance;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;
import jp.jobridge.attendance.service.AttendanceHistorySerializer.Change;

/** Contract only. No Spring bean, SQL, connection or fallback implementation.
 * All writes: lock staff then user then latest schedules/attendance, reauthorize current staff/authVersion,
 * call Guard exactly once on same thread with locked current snapshot and operation Instant.
 * READY permits one mutation only; actual generated id is supplied to Plan.after. Build complete history
 * from actual saved row using the Gate's history method. Persist row/history/success audit in one TX;
 * success audit must retain the confirmed warning/reason codes and actor/operation/target (no token, secret or raw payload).
 * Failure audit follows the existing separate failure path.
 * Return success only after commit. UNCHANGED keeps version and history; audit policy remains reserved.
 * Non-success except UNKNOWN/UNSAFE means no write or confirmed rollback. Never retry unknown outcome.
 */
public interface AttendanceRepository {
    record Read(Status status,Snapshot snapshot){public Read{Objects.requireNonNull(status);if((status==Status.READY)!=(snapshot!=null))throw new IllegalArgumentException("INVALID_READ");}}
    record RowRead(Status status,Attendance row){public RowRead{Objects.requireNonNull(status);if((status==Status.READY)!=(row!=null))throw new IllegalArgumentException("INVALID_ROW_READ");}}
    record Gate(Status status,Plan plan){public Gate{Objects.requireNonNull(status);if((status==Status.READY)!=(plan!=null&&plan.planned()))throw new IllegalArgumentException("INVALID_GATE");}
        public static Gate reject(Status s){return new Gate(s,null);}
        public Change history(Attendance saved){if(status!=Status.READY||plan.status()==Status.UNCHANGED||!plan.after(saved.id()).equals(saved))throw new IllegalArgumentException("INVALID_SAVED_ROW");return new jp.jobridge.attendance.service.AttendanceHistorySerializer().change(plan.premises().command().operation(),plan.before(),saved,plan.actorId(),plan.premises().command().reason(),plan.operationMs());}}
    record WriteResult(Status status,Attendance saved){public WriteResult{Objects.requireNonNull(status);if(jp.jobridge.attendance.dto.AttendanceManagementResult.successful(status)!=(saved!=null))throw new IllegalArgumentException("INVALID_WRITE_RESULT");}public static WriteResult of(Status s){return new WriteResult(s,null);}}
    @FunctionalInterface interface WriteGuard {Gate recheck(Snapshot latest,Instant operationTime);}
    Read read(StaffPrincipal actor,Command command,Instant requested);
    RowRead detail(StaffPrincipal actor,long id,Instant requested);
    /** Must authorize deleted access and read target plus history consistently; order by operatedAtEpochMs,id. */
    record HistoryRead(Status status,Attendance target,List<History> rows){public HistoryRead{Objects.requireNonNull(status);rows=List.copyOf(rows);if((status==Status.READY)!=(target!=null)||status!=Status.READY&&!rows.isEmpty())throw new IllegalArgumentException("INVALID_HISTORY_READ");}}
    HistoryRead history(StaffPrincipal actor,long id,Instant requested);
    WriteResult change(StaffPrincipal actor,Command command,Instant requested,String sourceAddress,WriteGuard guard);
    int PAGE_SIZE=20;
    record ListCriteria(java.time.LocalDate date,boolean deleted,Long userId,long page) {
        public ListCriteria {if(date==null||date.getYear()<1000||date.getYear()>9999||userId!=null&&userId<=0||page<1||page-1>Long.MAX_VALUE/PAGE_SIZE)throw new IllegalArgumentException("INVALID_LIST_CRITERIA");}
    }
    record ListEntry(Attendance row,jp.jobridge.attendance.model.User user){public ListEntry{Objects.requireNonNull(row);Objects.requireNonNull(user);}}
    record ListRead(Status status,List<ListEntry> rows,long total,long page){
        public ListRead{Objects.requireNonNull(status);rows=List.copyOf(rows);if(status==Status.READY?(total<0||page<1):(total!=0||page!=0||!rows.isEmpty()))throw new IllegalArgumentException("INVALID_LIST_READ");}
        public static ListRead of(Status s){return new ListRead(s,List.of(),0,0);}
    }
    /** Authorize inside read, including RESTORE for deleted rows. One consistent count/page snapshot;
     * exact day, optional user, deletion status; stable userId/id order, clamp page, join user without N+1. */
    ListRead list(StaffPrincipal actor,ListCriteria criteria,Instant requested);
}
