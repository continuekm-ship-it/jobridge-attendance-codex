package jp.jobridge.attendance.dto;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.service.DailyAttendanceCounter.Counts;
import jp.jobridge.attendance.service.AttendanceQueryCondition;

/** total is filtered row count, dayCounts is unfiltered scope counts only for single day. */
public record AttendanceSearchPage(Status status, LocalDate referenceDate, Instant asOf,
        List<AttendanceSearchRow> rows, long total, long page, Counts dayCounts) {
    public AttendanceSearchPage {
        Objects.requireNonNull(status); rows=List.copyOf(rows);
        if(status==Status.READY) {
            long size=AttendanceQueryCondition.PAGE_SIZE, max=total==0?1:(total-1)/size+1;
            if(referenceDate==null || asOf==null || total<0 || page<1 || page>max
                    || rows.size()!=Math.min(size,total-(page-1)*size)) throw new IllegalArgumentException("INVALID_QUERY_PAGE");
        } else if(referenceDate!=null || asOf!=null || !rows.isEmpty() || total!=0 || page!=0 || dayCounts!=null)
            throw new IllegalArgumentException("INVALID_FAILED_QUERY_PAGE");
    }
    public static AttendanceSearchPage failure(Status status){if(status==Status.READY)throw new IllegalArgumentException();return new AttendanceSearchPage(status,null,null,List.of(),0,0,null);}
    @Override public String toString(){return "AttendanceSearchPage["+status+"]";}
}
