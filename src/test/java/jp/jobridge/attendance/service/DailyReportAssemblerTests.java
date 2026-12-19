package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.ReportRepository.UserEvidence;
import jp.jobridge.attendance.service.DailyTargetResolver.*;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.service.AttendanceQueryAssemblerTests.*;
import static org.junit.jupiter.api.Assertions.*;

class DailyReportAssemblerTests {
    private final DailyReportAssembler assembler = new DailyReportAssembler();
    private UserEvidence evidence(User u,List<UserStatusHistory> h,Attendance... a) {
        return new UserEvidence(u,h,List.of(a),List.of(),List.of());
    }
    @Test void imp07T01T02DailyMatchesExisting() {
        var u=user(1,null,UserStatus.ACTIVE); var a=row(1,1,DAY,AttendanceType.ONSITE,true,false,true);
        var report=assembler.assemble(new ReportCriteria(DAY,DAY,null),DAY,NOW,List.of(evidence(u,List.of(),a),evidence(user(2,null,UserStatus.ACTIVE),List.of())));
        var existing=page(AttendanceQueryCondition.day(DAY,1),current(1,a),current(2));
        assertEquals(existing.dayCounts(),report.dayCounts()); assertEquals(1,report.aggregate().facility().onsiteDays());
    }
    @Test void imp07T03EmptyIsReady() {
        var r=assembler.assemble(new ReportCriteria(DAY,DAY,null),DAY,NOW,List.of());
        assertEquals(0,r.dayCounts().target()); assertEquals(0,r.aggregate().facility().usageDays()); assertTrue(r.users().isEmpty());
    }
    @Test void imp07T04T05T06T07HistoryAndActual() {
        var d=DAY.minusDays(1); var u=user(1,null,UserStatus.ENDED); var v=user(2,null,UserStatus.ACTIVE); var w=user(3,null,UserStatus.ENDED);
        var r=assembler.assemble(new ReportCriteria(d,d,null),DAY,NOW,List.of(evidence(u,List.of(),row(1,1,d,AttendanceType.REMOTE,true,false,true)),evidence(v,List.of()),evidence(w,List.of(hist(w,d,UserStatus.SUSPENDED)),row(3,3,d,AttendanceType.ONSITE,true,false,true))));
        assertEquals(2,r.aggregate().facility().usageDays()); assertEquals(3,r.aggregate().reviews().size()); assertEquals(2,r.users().size());
        assertEquals(1,r.dayCounts().historyReview()); assertEquals(2,r.dayCounts().inconsistent());
    }
    @Test void imp07T04EnrollmentInclusive() {
        var u=new User(1,"架空",null,DAY,DAY,UserStatus.ACTIVE,1,0,0);
        var r=assembler.assemble(new ReportCriteria(DAY,DAY,1L),DAY,NOW,List.of(evidence(u,List.of())));
        assertEquals(Decision.TARGET,r.dailyRows().getFirst().decision()); assertEquals(1,r.dayCounts().unconfirmed());
    }
    @Test void imp07T35T36FullDatesIncludingFuture() {
        var u=user(1,null,UserStatus.ACTIVE); var d=DAY.minusDays(1);
        var r=assembler.assemble(new ReportCriteria(d,DAY.plusDays(1),1L),DAY,NOW,List.of(evidence(u,List.of(hist(u,d,UserStatus.ACTIVE)))));
        assertEquals(List.of(d,DAY,DAY.plusDays(1)),r.dailyRows().stream().map(x->x.date()).toList());
        assertEquals(Decision.FUTURE_DATE,r.dailyRows().getLast().decision()); assertNull(r.dailyRows().getLast().view());
        assertEquals(0,r.aggregate().facility().usageUnconfirmed());
    }
    @Test void imp07T37T38HistoryUnknownAndOutside() {
        var u=user(1,null,UserStatus.SUSPENDED); var d=DAY.minusDays(1);
        var r=assembler.assemble(new ReportCriteria(d,DAY,1L),DAY,NOW,List.of(evidence(u,List.of())));
        assertEquals(Decision.REVIEW_REQUIRED,r.dailyRows().getFirst().decision());
        assertEquals(Decision.OUTSIDE_TARGET,r.dailyRows().getLast().decision()); assertTrue(r.dailyRows().getLast().reasons().contains(Reason.NON_ACTIVE));
        assertTrue(r.users().isEmpty());
    }
    @Test void imp07T37OutsideEnrollment() {
        var u=new User(1,"架空",null,DAY.plusDays(1),null,UserStatus.ACTIVE,1,0,0);
        var r=assembler.assemble(new ReportCriteria(DAY,DAY,1L),DAY,NOW,List.of(evidence(u,List.of())));
        assertEquals(Set.of(Reason.OUTSIDE_ENROLLMENT),r.dailyRows().getFirst().reasons());
    }
    @Test void imp07T39T40SavedVersusReferenceAux() {
        var u=user(1,null,UserStatus.ACTIVE); var d=DAY.minusDays(1);
        var base=new BaseSchedule(8,1,d,LocalTime.of(10,0),END,1,1,0,0);
        var r=assembler.assemble(new ReportCriteria(d,DAY,1L),DAY,NOW,List.of(new UserEvidence(u,List.of(hist(u,d,UserStatus.ACTIVE)),List.of(row(1,1,d,AttendanceType.ONSITE,true,false,true)),List.of(base),List.of())));
        assertEquals(START,r.dailyRows().getFirst().view().plannedStart()); assertNull(r.dailyRows().getFirst().referenceSchedule());
        assertEquals(LocalTime.of(10,0),r.dailyRows().getLast().referenceSchedule().startTime()); assertNull(r.dailyRows().getLast().view().metrics());
    }
    @Test void imp07T41DailyOverrideBlank() {
        var u=user(1,null,UserStatus.ACTIVE); var base=new BaseSchedule(8,1,DAY,START,END,1,1,0,0);
        var daily=new DailySchedule(9,1,DAY,null,END,1,1,0,0);
        var r=assembler.assemble(new ReportCriteria(DAY,DAY,1L),DAY,NOW,List.of(new UserEvidence(u,List.of(),List.of(),List.of(base),List.of(daily))));
        assertNull(r.dailyRows().getFirst().referenceSchedule().startTime()); assertEquals(new ScheduleResolver().resolve(1,DAY,List.of(base),List.of(daily)),r.dailyRows().getFirst().referenceSchedule());
    }
    @Test void imp07T42IndividualScopeAux() {
        var u=user(1,null,UserStatus.ACTIVE); var v=user(2,null,UserStatus.ACTIVE);
        var a=evidence(u,List.of(),row(1,1,DAY,AttendanceType.ONSITE,true,false,true));
        var b=evidence(v,List.of(),row(2,2,DAY,AttendanceType.REMOTE,true,false,true));
        assertEquals(2,assembler.assemble(new ReportCriteria(DAY,DAY,null),DAY,NOW,List.of(a,b)).aggregate().facility().usageDays());
        assertEquals(1,assembler.assemble(new ReportCriteria(DAY,DAY,1L),DAY,NOW,List.of(a)).aggregate().facility().usageDays());
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(new ReportCriteria(DAY,DAY,1L),DAY,NOW,List.of(b)));
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(new ReportCriteria(DAY,DAY,1L),DAY,NOW,List.of(a,b)));
    }
    @Test void invalidEvidenceFails() {
        var u=user(1,null,UserStatus.ACTIVE); var q=new ReportCriteria(DAY,DAY,null); var a=evidence(u,List.of());
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(q,DAY,NOW,List.of(a,a)));
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(q,DAY,NOW,List.of(evidence(u,List.of(),row(1,1,DAY.minusDays(1),AttendanceType.ONSITE,true,false,true)))));
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(q,DAY,NOW,List.of(evidence(u,List.of(),row(1,2,DAY,AttendanceType.ONSITE,true,false,true)))));
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(q,DAY,NOW,List.of(evidence(u,List.of(),row(1,1,DAY,AttendanceType.ONSITE,true,false,true),row(2,1,DAY,AttendanceType.REMOTE,true,false,true)))));
    }
    @Test void futureActiveRejected() {
        var d=DAY.plusDays(1);var u=user(1,null,UserStatus.ACTIVE);
        assertThrows(IllegalArgumentException.class,()->assembler.assemble(new ReportCriteria(d,d,1L),DAY,NOW,List.of(evidence(u,List.of(),row(1,1,d,AttendanceType.ONSITE,true,false,true)))));
    }
    @Test void imp07T16T17Criteria() {
        var q=ReportCriteria.monthly(YearMonth.of(2028,2),null); assertEquals(LocalDate.of(2028,2,29),q.to());
        assertDoesNotThrow(()->new ReportCriteria(DAY,DAY.plusDays(365),null));
        assertThrows(IllegalArgumentException.class,()->new ReportCriteria(DAY,DAY.plusDays(366),null));
        assertThrows(IllegalArgumentException.class,()->new ReportCriteria(DAY,DAY.minusDays(1),null));
        assertThrows(IllegalArgumentException.class,()->new ReportCriteria(DAY,DAY,0L));
    }
}
