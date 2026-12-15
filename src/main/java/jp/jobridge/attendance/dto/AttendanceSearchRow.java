package jp.jobridge.attendance.dto;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.DailyTargetResolver.*;

/** Minimal read view. No note, credentials or write authority. Reference plans are not saved plans. */
public record AttendanceSearchRow(long userId, String userName, String nameKana, LocalDate date,
        Long attendanceId, AttendanceType type, AttendanceState state, Decision decision, Set<Reason> reasons,
        LocalTime plannedStart, LocalTime plannedEnd, Attendance.Source savedSource, ResolvedSchedule referenceSchedule,
        Long actualStart, Long actualEnd, AttendanceMetrics metrics) {
    public AttendanceSearchRow {
        if(userId<=0 || userName==null || date==null || decision==null || reasons==null
                || decision!=Decision.TARGET && decision!=Decision.REVIEW_REQUIRED) throw new IllegalArgumentException("INVALID_QUERY_ROW");
        reasons=Set.copyOf(reasons);
        if(attendanceId!=null) {
            if(attendanceId<=0 || decision!=Decision.TARGET || type==null || state==null || state==AttendanceState.DELETED
                    || state==AttendanceState.UNCONFIRMED || savedSource==null || referenceSchedule!=null || metrics==null)
                throw new IllegalArgumentException("INVALID_SAVED_QUERY_ROW");
        } else if(type!=null || savedSource!=null || metrics!=null || actualStart!=null || actualEnd!=null
                || plannedStart!=null || plannedEnd!=null
                || (decision==Decision.TARGET ? state!=AttendanceState.UNCONFIRMED || referenceSchedule==null || !reasons.isEmpty()
                    : state!=null || referenceSchedule!=null || !reasons.equals(Set.of(Reason.HISTORY_UNKNOWN))))
            throw new IllegalArgumentException("INVALID_UNREGISTERED_QUERY_ROW");
        if(referenceSchedule!=null && (referenceSchedule.userId()!=userId || !referenceSchedule.targetDate().equals(date)))
            throw new IllegalArgumentException("INVALID_REFERENCE_SCHEDULE");
    }
    public boolean inconsistent(){return attendanceId!=null && !reasons.isEmpty();}
    public boolean historyReview(){return decision==Decision.REVIEW_REQUIRED;}
    @Override public String toString(){return "AttendanceSearchRow[REDACTED]";}
}
