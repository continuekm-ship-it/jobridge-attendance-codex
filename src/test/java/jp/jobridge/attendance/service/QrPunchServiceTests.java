package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.dto.QrPunchResult;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.QrPunchService.State.*;
import static jp.jobridge.attendance.service.QrCredentialServiceTests.*;

class QrPunchServiceTests {
    static final long TERM=7;
    static final LocalTime START=LocalTime.of(9,0), END=LocalTime.of(17,0);
    static final long ACTUAL=DAY.atTime(9,0).atZone(ZoneId.of("Asia/Tokyo")).toEpochSecond();
    static final QrPunchService.Schedule BASE=new QrPunchService.Schedule(1,DAY,START,END,Attendance.Source.BASE);
    static Attendance row(long id,boolean deleted,boolean finished,AttendanceType type,RegistrationMethod method,long version,long updated){
        Long start=type==AttendanceType.ABSENT?null:ACTUAL;
        Long end=start!=null&&finished?ACTUAL+3600:null;
        return new Attendance(id,1,DAY,type,START,END,Attendance.Source.CORRECTION,start,end,null,
                start==null?null:method,end==null?null:method,null,5L,6L,3L,deleted,deleted?NOW-1000:null,deleted?5L:null,version,NOW-10000,updated);
    }
    static final Attendance OPEN=row(42,false,false,AttendanceType.ONSITE,RegistrationMethod.MANUAL,4,NOW-1);
    final QrPunchService svc=new QrPunchService();
    QrPunchService.Plan plan(Long scan,QrPunchService.Schedule schedule,Attendance... rows){return svc.plan(USER,TERM,NOW,scan,List.of(rows),schedule);}
    @Test void startUsesRealGeneratedIdAndNoStaff(){var p=plan(null,BASE);assertEquals(PLAN,p.state());var a=p.after(99);assertEquals(99L,a.id());assertEquals(1L,a.version());assertEquals(AttendanceType.ONSITE,a.attendanceType());assertEquals(RegistrationMethod.QR,a.startMethod());assertEquals(null,a.endMethod());assertEquals(null,a.createdByStaffId());assertEquals(null,a.updatedByStaffId());assertEquals(Long.valueOf(TERM),a.terminalId());assertEquals(Long.valueOf(NOW/1000),a.actualStartAtEpochS());assertEquals(NOW,a.createdAtEpochMs());}
    @Test void startBaseSnapshot(){var a=plan(null,BASE).after(99);assertEquals(START,a.scheduledStartTime());assertEquals(END,a.scheduledEndTime());assertEquals(Attendance.Source.BASE,a.scheduleSource());}
    @Test void startDailyPartialNull(){var a=plan(null,new QrPunchService.Schedule(1,DAY,null,END,Attendance.Source.DAILY)).after(99);assertEquals(null,a.scheduledStartTime());assertEquals(END,a.scheduledEndTime());assertEquals(Attendance.Source.DAILY,a.scheduleSource());}
    @Test void startDailyBothNull(){var a=plan(null,new QrPunchService.Schedule(1,DAY,null,null,Attendance.Source.DAILY)).after(99);assertEquals(null,a.scheduledStartTime());assertEquals(null,a.scheduledEndTime());assertEquals(Attendance.Source.DAILY,a.scheduleSource());}
    @Test void startUnset(){var a=plan(null,new QrPunchService.Schedule(1,DAY,null,null,Attendance.Source.UNSET)).after(99);assertEquals(Attendance.Source.UNSET,a.scheduleSource());assertEquals(null,a.scheduledStartTime());}
    @Test void startScheduleMismatchStops(){assertEquals(STOP,plan(null,null).state());assertEquals(STOP,plan(null,new QrPunchService.Schedule(2,DAY,START,END,Attendance.Source.BASE)).state());assertEquals(STOP,plan(null,new QrPunchService.Schedule(1,DAY.minusDays(1),START,END,Attendance.Source.BASE)).state());}
    @Test void scheduleRejectsCorrectionAndInvalidUnset(){assertThrows(IllegalArgumentException.class,()->new QrPunchService.Schedule(1,DAY,START,END,Attendance.Source.CORRECTION));assertThrows(IllegalArgumentException.class,()->new QrPunchService.Schedule(1,DAY,START,null,Attendance.Source.UNSET));}
    @Test void endPreservesManualStartAndCreator(){var a=plan(null,null,OPEN).after(42);assertEquals(OPEN.actualStartAtEpochS(),a.actualStartAtEpochS());assertEquals(RegistrationMethod.MANUAL,a.startMethod());assertEquals(RegistrationMethod.QR,a.endMethod());assertEquals(OPEN.createdByStaffId(),a.createdByStaffId());assertEquals(null,a.updatedByStaffId());assertEquals(Long.valueOf(TERM),a.terminalId());assertEquals(5L,a.version());assertEquals(OPEN.createdAtEpochMs(),a.createdAtEpochMs());assertEquals(NOW,a.updatedAtEpochMs());}
    @Test void endDoesNotResolveScheduleAgain(){var a=plan(null,BASE,OPEN).after(42);assertEquals(OPEN.scheduleSource(),a.scheduleSource());assertEquals(OPEN.scheduledStartTime(),a.scheduledStartTime());assertEquals(OPEN.scheduledEndTime(),a.scheduledEndTime());}
    @Test void endKeepsId(){var p=plan(null,null,OPEN);assertThrows(IllegalArgumentException.class,()->p.after(43));assertEquals(42L,p.after(42).id());}
    @Test void endQrStartKeepsMethod(){var a=plan(null,null,row(42,false,false,AttendanceType.ONSITE,RegistrationMethod.QR,4,NOW-1)).after(42);assertEquals(RegistrationMethod.QR,a.startMethod());assertEquals(RegistrationMethod.QR,a.endMethod());}
    @Test void completedRejectDoesNotProduceUpdate(){var p=plan(null,null,row(42,false,true,AttendanceType.ONSITE,RegistrationMethod.QR,4,NOW-1));assertEquals(BUSINESS_REJECT,p.state());assertEquals(QrPunchResult.Code.ALREADY_FINISHED,p.resultCandidate(null).code());assertThrows(IllegalStateException.class,()->p.after(42));}
    @Test void remoteAndAbsentReject(){for(var t:List.of(AttendanceType.REMOTE,AttendanceType.ABSENT))assertEquals(QrPunchResult.Code.REMOTE_OR_ABSENT,plan(null,null,row(42,false,false,t,RegistrationMethod.MANUAL,4,NOW-1)).resultCandidate(null).code());}
    @Test void deletedOnlyReject(){assertEquals(QrPunchResult.Code.DELETED_ONLY,plan(null,BASE,row(42,true,false,AttendanceType.ONSITE,RegistrationMethod.MANUAL,4,NOW-1)).resultCandidate(null).code());}
    @Test void activePlusDeletedUsesActive(){assertEquals(OPEN,plan(null,null,row(43,true,false,AttendanceType.ONSITE,RegistrationMethod.MANUAL,4,NOW-1),OPEN).before());}
    @Test void cooldownKeepsExpectedScan(){var p=plan(NOW-59999,BASE);assertEquals(BUSINESS_REJECT,p.state());assertEquals(Long.valueOf(NOW-59999),p.expectedLastSuccessEpochMs());assertEquals(QrPunchResult.Code.COOLDOWN,p.resultCandidate(null).code());assertEquals(PLAN,plan(NOW-60000,BASE).state());}
    @Test void reverseClockStops(){var p=plan(NOW+1,BASE);assertEquals(STOP,p.state());assertThrows(IllegalStateException.class,()->p.resultCandidate(null));}
    @Test void overflowOrFutureUpdateStops(){assertEquals(STOP,plan(null,null,row(42,false,false,AttendanceType.ONSITE,RegistrationMethod.MANUAL,Long.MAX_VALUE,NOW-1)).state());assertEquals(STOP,plan(null,null,row(42,false,false,AttendanceType.ONSITE,RegistrationMethod.MANUAL,4,NOW+1)).state());}
    @Test void resultCandidateBindsExactRow(){var p=plan(null,BASE);var a=p.after(99);var r=p.resultCandidate(a);assertEquals(QrPunchResult.Type.CHECK_IN,r.type());assertEquals(Long.valueOf(99),r.attendanceId());assertEquals(Long.valueOf(NOW/1000),r.actualAtEpochS());assertEquals(USER.name(),r.displayName());assertThrows(IllegalArgumentException.class,()->p.resultCandidate(OPEN));}
    @Test void endResultAndNoPretendSuccess(){var p=plan(null,null,OPEN);assertEquals(QrPunchResult.Type.CHECK_OUT,p.resultCandidate(p.after(42)).type());assertThrows(IllegalArgumentException.class,()->p.resultCandidate(null));}
    @org.junit.jupiter.api.Test void invalidQrPlanIsAUserlessRejectionWithoutAnyUpdate() {
        var plan = new QrPunchService().invalidQr(7, 1_000);
        org.junit.jupiter.api.Assertions.assertEquals(QrPunchService.State.BUSINESS_REJECT, plan.state());
        var result = plan.resultCandidate(null);
        org.junit.jupiter.api.Assertions.assertEquals(jp.jobridge.attendance.dto.QrPunchResult.Code.INVALID_QR, result.code());
        org.junit.jupiter.api.Assertions.assertNull(result.userId());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> plan.after(1));
        org.junit.jupiter.api.Assertions.assertEquals(QrPunchService.State.STOP, new QrPunchService().invalidQr(0, 1_000).state());
    }
}
