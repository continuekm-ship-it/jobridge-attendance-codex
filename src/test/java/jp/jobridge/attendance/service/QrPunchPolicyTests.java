package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.QrPunchPolicy.Decision.*;

class QrPunchPolicyTests {
    private static final LocalDate DAY=LocalDate.of(2026,12,15);
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final long NOW=DAY.atTime(15,0).atZone(JST).toInstant().toEpochMilli();
    private final QrPunchPolicy p=new QrPunchPolicy();
    private static User user(UserStatus status,LocalDate start,LocalDate end) { return new User(1,"架空利用者",null,start,end,status,1,0,0); }
    private static final User ACTIVE=user(UserStatus.ACTIVE,DAY.minusDays(1),null);
    private static Attendance row(long id, long userId, LocalDate d, AttendanceType type, boolean finished, boolean deleted, RegistrationMethod method, boolean future) {
        Long start=type==AttendanceType.ABSENT?null:d.atTime(future?16:9,0).atZone(JST).toEpochSecond();
        Long end=start==null||!finished?null:d.atTime(14,0).atZone(JST).toEpochSecond();
        return new Attendance(id,userId,d,type,null,null,Attendance.Source.UNSET,start,end,null,
                start==null?null:method,end==null?null:method,null,1L,null,null,deleted,deleted?NOW-1:null,deleted?2L:null,1,NOW-1000,NOW);
    }
    private static Attendance onsite(boolean finished,boolean deleted,RegistrationMethod method) { return row(42,1,DAY,AttendanceType.ONSITE,finished,deleted,method,false); }
    private QrPunchPolicy.Decision decide(Attendance... rows) { return p.evaluate(ACTIVE,NOW,null,List.of(rows)); }
    @Test void qrT41NoAttendance() { assertEquals(CHECK_IN,decide()); }
    @Test void qrT42OnsiteStartOnly() { assertEquals(CHECK_OUT,decide(onsite(false,false,RegistrationMethod.QR))); }
    @Test void qrT43ManualStartEligibleForQrEnd() { var r=onsite(false,false,RegistrationMethod.MANUAL); assertEquals(CHECK_OUT,decide(r)); assertEquals(RegistrationMethod.MANUAL,r.startMethod()); }
    @Test void qrT44Finished() { assertEquals(ALREADY_FINISHED,decide(onsite(true,false,RegistrationMethod.QR))); }
    @Test void qrT45RemoteAndAbsent() { for(boolean end:List.of(false,true)) assertEquals(REMOTE_OR_ABSENT,decide(row(42,1,DAY,AttendanceType.REMOTE,end,false,RegistrationMethod.MANUAL,false))); assertEquals(REMOTE_OR_ABSENT,decide(row(42,1,DAY,AttendanceType.ABSENT,false,false,RegistrationMethod.MANUAL,false))); }
    @Test void qrT46DeletedOnly() { assertEquals(DELETED_ONLY,decide(onsite(false,true,RegistrationMethod.QR))); }
    @Test void qrT47ActiveAndDeleted() { var old=row(43,1,DAY,AttendanceType.ONSITE,true,true,RegistrationMethod.MANUAL,false); assertEquals(CHECK_OUT,decide(old,onsite(false,false,RegistrationMethod.QR))); assertEquals(ALREADY_FINISHED,decide(onsite(true,false,RegistrationMethod.QR),old)); }
    @Test void inconsistentSnapshotsReject() { var a=onsite(false,false,RegistrationMethod.QR); assertEquals(INVALID_SNAPSHOT,decide(a,a)); assertEquals(INVALID_SNAPSHOT,decide(a,row(43,1,DAY,AttendanceType.ONSITE,false,false,RegistrationMethod.QR,false))); assertEquals(INVALID_SNAPSHOT,decide(row(43,2,DAY,AttendanceType.ONSITE,false,false,RegistrationMethod.QR,false))); assertEquals(INVALID_SNAPSHOT,p.evaluate(ACTIVE,NOW,null,Arrays.asList((Attendance)null))); assertEquals(INVALID_SNAPSHOT,p.evaluate(ACTIVE,NOW,null,null)); }
    @Test void qrT48PreviousDayOutsideSnapshot() { var prev=row(43,1,DAY.minusDays(1),AttendanceType.ONSITE,false,false,RegistrationMethod.QR,false); assertEquals(INVALID_SNAPSHOT,decide(prev)); assertEquals(CHECK_IN,decide()); }
    @Test void qrT49EnrollmentInclusive() { assertEquals(CHECK_IN,p.evaluate(user(UserStatus.ACTIVE,DAY,DAY),NOW,null,List.of())); assertEquals(INELIGIBLE,p.evaluate(user(UserStatus.ACTIVE,DAY.plusDays(1),null),NOW,null,List.of())); assertEquals(INELIGIBLE,p.evaluate(user(UserStatus.ACTIVE,DAY.minusDays(2),DAY.minusDays(1)),NOW,null,List.of())); }
    @Test void qrT50NonActiveCannotPunch() { for(UserStatus status:UserStatus.values()) if(status!=UserStatus.ACTIVE) assertEquals(INELIGIBLE,p.evaluate(user(status,DAY,null),NOW,null,List.of())); }
    @Test void qrT09T10T11IssueDifferentFromPunch() { assertTrue(p.eligibleForIssue(user(UserStatus.ACTIVE,DAY.plusDays(1),null),DAY)); assertTrue(p.eligibleForIssue(user(UserStatus.SUSPENDED,DAY.plusDays(1),null),DAY)); assertTrue(p.eligibleForIssue(user(UserStatus.ACTIVE,DAY,DAY),DAY)); assertFalse(p.eligibleForIssue(user(UserStatus.ACTIVE,DAY.minusDays(2),DAY.minusDays(1)),DAY)); for(UserStatus status:UserStatus.values()) if(status!=UserStatus.ACTIVE&&status!=UserStatus.SUSPENDED) assertFalse(p.eligibleForIssue(user(status,DAY,null),DAY)); assertFalse(p.eligibleForIssue(null,DAY)); }
    @Test void qrT54JstDateBoundary() { long midnight=DAY.atStartOfDay(JST).toInstant().toEpochMilli(); assertEquals(DAY.minusDays(1),p.targetDate(midnight-1)); assertEquals(DAY,p.targetDate(midnight)); }
    @Test void qrT55Cooldown59999() { assertEquals(COOLDOWN,p.evaluate(ACTIVE,NOW,NOW-59_999,List.of())); }
    @Test void qrT56Cooldown60000() { assertEquals(CHECK_IN,p.evaluate(ACTIVE,NOW,NOW-60_000,List.of())); }
    @Test void qrT57CrossMidnightCooldown() { long midnight=DAY.atStartOfDay(JST).toInstant().toEpochMilli(); assertEquals(COOLDOWN,p.evaluate(ACTIVE,midnight+10_000,midnight-49_999,List.of())); assertEquals(CHECK_IN,p.evaluate(ACTIVE,midnight+10_000,midnight-50_000,List.of())); }
    @Test void qrT61NegativeElapsed() { assertEquals(CLOCK_REVERSED,p.evaluate(ACTIVE,NOW,NOW+1,List.of())); }
    @Test void qrT63EndBeforeStart() { assertEquals(INVALID_ACTUAL_TIME,decide(row(42,1,DAY,AttendanceType.ONSITE,false,false,RegistrationMethod.QR,true))); }
    @Test void sameSecondEndIsNotBeforeStart() { var r=onsite(false,false,RegistrationMethod.QR); assertEquals(CHECK_OUT,p.evaluate(ACTIVE,r.actualStartAtEpochS()*1000,null,List.of(r))); }
    @Test void outsideDbDateRangeRejects() { assertThrows(IllegalArgumentException.class,()->p.targetDate(Long.MAX_VALUE)); assertEquals(INVALID_ACTUAL_TIME,p.evaluate(ACTIVE,Long.MAX_VALUE,null,List.of())); }
    @Test void invalidTimeAndMissingUser() { assertEquals(INVALID_ACTUAL_TIME,p.evaluate(ACTIVE,-1,null,List.of())); assertEquals(INVALID_ACTUAL_TIME,p.evaluate(ACTIVE,NOW,-1L,List.of())); assertEquals(INVALID_SNAPSHOT,p.evaluate(null,NOW,null,List.of())); }
}
