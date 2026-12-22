package jp.jobridge.attendance.dto;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;

/** Public projections: never expose a server-side confirmation snapshot or claim. */
public final class ScheduleManagementResult {
    private ScheduleManagementResult() {}
    public enum Status { READY, CONFIRMATION_REQUIRED, CONFIRMED, CREATED, UPDATED, UNCHANGED,
        ALREADY_COMPLETED, PROCESSING, TOKEN_REJECTED, CAPACITY, RECONFIRM_REQUIRED,
        DENIED, UNAVAILABLE, INVALID_INPUT, NOT_FOUND, CONFLICT, PAST_DATE, OUTSIDE_ENROLLMENT,
        READ_ONLY, COPY_UNAVAILABLE, INCONSISTENT_STATE, CLOCK_REGRESSION, VERSION_OVERFLOW,
        NOT_STARTED, ROLLED_BACK, COMMIT_UNKNOWN, COMMITTED_UNSAFE, INTERNAL_ERROR }
    public record Preview(Status status, String token, Command command, Times before,
                          LocalDate nextBaseExclusive, List<LocalDate> dailyOverrides,
                          List<LocalDate> activeAffected, List<LocalDate> deletedAffected, Set<Warning> warnings) {
        public Preview { dailyOverrides=List.copyOf(dailyOverrides); activeAffected=List.copyOf(activeAffected);
            deletedAffected=List.copyOf(deletedAffected); warnings=Set.copyOf(warnings); }
        public static Preview failure(Status s) { return new Preview(s,null,null,null,null,List.of(),List.of(),List.of(),Set.of()); }
        @Override public String toString(){return "SchedulePreview["+status+"]";}
    }
    public record Mutation(Status status, Long scheduleId, Long version) {
        public static Mutation of(Status s) {return new Mutation(s,null,null);}
        @Override public String toString(){return "ScheduleMutation["+status+"]";}
    }
    public record BaseView(Status status, User user, LocalDate today, ResolvedSchedule current, BaseSchedule currentRow,
                           List<BaseSchedule> past, List<BaseSchedule> future) {
        public BaseView {past=List.copyOf(past);future=List.copyOf(future);}
        public static BaseView failure(Status s){return new BaseView(s,null,null,null,null,List.of(),List.of());}
        @Override public String toString(){return "BaseView["+status+"]";}
    }
    public record DailyView(Status status, User user, YearMonth month, LocalDate date,
                            List<DailySchedule> rows, ResolvedSchedule resolved, List<WeekDay> week) {
        public DailyView {rows=List.copyOf(rows);week=List.copyOf(week);}
        public static DailyView failure(Status s){return new DailyView(s,null,null,null,List.of(),null,List.of());}
        @Override public String toString(){return "DailyView["+status+"]";}
    }
    /** One row of the read-only weekly overview (display only; resolved by the same resolver as the daily screen). */
    public record WeekDay(ResolvedSchedule resolved, String youbi, boolean weekend) {}
    public record CopyResult(Status status, Times times) {
        @Override public String toString(){return "ScheduleCopy["+status+"]";}
    }
}
