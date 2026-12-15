package jp.jobridge.attendance.dto;

import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Warning;
import jp.jobridge.attendance.service.AttendanceChangePolicy.Values;

public final class AttendanceManagementResult {
    private AttendanceManagementResult() {}
    public enum Status { READY, CONFIRMATION_REQUIRED, CONFIRMED, RECONFIRM_REQUIRED, CREATED, CORRECTED,
        DELETED, RESTORED, UNCHANGED, UNAVAILABLE, DENIED, NOT_FOUND, INPUT_INVALID, ACTIVE_EXISTS,
        VERSION_CONFLICT, INVALID_STATE, TOKEN_REJECTED, TOKEN_MISMATCH, IN_PROGRESS, LIMIT_REACHED,
        ROLLED_BACK, COMMIT_UNKNOWN, COMMITTED_UNSAFE, CLOCK_INVALID, INTERNAL_ERROR }
    public record PreviewData(long userId,java.time.LocalDate date,long targetId,long expectedVersion,
                              String operation,Attendance before,Values proposed,String reason,long nextVersion) {
        @Override public String toString(){return "AttendancePreviewData[REDACTED]";}
    }
    public record Preview(Status status, String token, Set<Warning> warnings, PreviewData data) {
        public Preview { Objects.requireNonNull(status); warnings=Set.copyOf(warnings);
            if((status==Status.READY||status==Status.CONFIRMATION_REQUIRED)!=(token!=null&&data!=null))throw new IllegalArgumentException("INVALID_PREVIEW"); }
        public static Preview of(Status s) { return new Preview(s,null,Set.of(),null); }
        @Override public String toString(){return "AttendancePreview["+status+"]";}
    }
    public record Mutation(Status status, Long attendanceId, Long version) {
        public Mutation { Objects.requireNonNull(status); boolean success=successful(status);
            if(success ? attendanceId==null || attendanceId<=0 || version==null || version<=0 : attendanceId!=null || version!=null)
                throw new IllegalArgumentException("INVALID_MUTATION_RESULT"); }
        public static Mutation of(Status s){return new Mutation(s,null,null);}
    }
    public static boolean successful(Status s){return s==Status.CREATED||s==Status.CORRECTED||s==Status.DELETED||s==Status.RESTORED||s==Status.UNCHANGED;}
    public record Detail(Status status, Attendance row, AttendanceState state, AttendanceMetrics metrics) {
        public Detail { Objects.requireNonNull(status); if((status==Status.READY)!=(row!=null&&state!=null&&metrics!=null))throw new IllegalArgumentException("INVALID_DETAIL"); }
        public static Detail of(Status s){return new Detail(s,null,null,null);}
        @Override public String toString(){return "AttendanceDetail["+status+"]";}
    }
    public record History(long id,long attendanceId,String operation,String beforeJson,String afterJson,long staffId,String reason,long operatedAtEpochMs) {
        public History {if(id<=0||attendanceId<=0||staffId<=0||!Set.of("CREATE","CORRECT","DELETE","RESTORE").contains(operation)
                ||afterJson==null||("CREATE".equals(operation)!=(beforeJson==null)))throw new IllegalArgumentException("INVALID_HISTORY");}
        @Override public String toString(){return "AttendanceHistory[REDACTED]";}
    }
    public record HistoryView(Status status,List<History> rows){public HistoryView{Objects.requireNonNull(status);rows=List.copyOf(rows);if(status!=Status.READY&&!rows.isEmpty())throw new IllegalArgumentException("INVALID_HISTORY_VIEW");}}
    public record ListRow(Attendance row,String userName,AttendanceState state,AttendanceMetrics metrics){
        public ListRow{Objects.requireNonNull(row);Objects.requireNonNull(userName);Objects.requireNonNull(state);Objects.requireNonNull(metrics);}
        @Override public String toString(){return "AttendanceListRow[REDACTED]";}
    }
    public record Listing(Status status,List<ListRow> rows,long total,long page){
        public Listing{Objects.requireNonNull(status);rows=List.copyOf(rows);if(status==Status.READY?(total<0||page<1):(total!=0||page!=0||!rows.isEmpty()))throw new IllegalArgumentException("INVALID_ATTENDANCE_LIST");}
        public static Listing of(Status s){return new Listing(s,List.of(),0,0);}
    }
}
