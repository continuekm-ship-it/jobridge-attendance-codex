package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScheduleChangePolicyTests {
    private final ScheduleChangePolicy policy=new ScheduleChangePolicy();
    private static final Instant NOW=Instant.parse("2026-12-15T00:00:00Z");
    private static final LocalDate TODAY=LocalDate.of(2026,12,15), NEXT=TODAY.plusDays(5);
    private static final StaffPrincipal STAFF=new StaffPrincipal(1,StaffRole.STAFF,1,false);
    private static final Times OLD=new Times(LocalTime.of(9,0),LocalTime.of(15,0));
    private static final Times NEW=new Times(LocalTime.of(10,0),LocalTime.of(16,0));
    private static final Times EMPTY=new Times(null,null);
    private static User user(UserStatus state,LocalDate start,LocalDate end,long version) {
        return new User(1,"架空利用者",null,start,end,state,version,0,0);
    }
    private static User normal(){return user(UserStatus.ACTIVE,TODAY.minusDays(10),null,1);}
    private static UserStatusHistory history(User u){return new UserStatusHistory(1,u.id(),TODAY.minusDays(10),u.status(),u.enrollmentStartDate(),u.enrollmentEndDate(),1,0);}
    private static Snapshot snap(User u,List<BaseSchedule> b,List<DailySchedule> d,List<AttendanceRef> a){return new Snapshot(u,history(u),b,d,a);}
    private static Snapshot empty(){return snap(normal(),List.of(),List.of(),List.of());}
    private static BaseSchedule base(long id,LocalDate date,Times t,long version){return new BaseSchedule(id,1,date,t.start(),t.end(),1,version,0,0);}
    private static DailySchedule daily(long id,LocalDate date,Times t,long version){return new DailySchedule(id,1,date,t.start(),t.end(),1,version,0,0);}
    private static AttendanceRef att(long id,LocalDate date,long v,boolean deleted){return new AttendanceRef(id,1,date,v,deleted,0);}
    private static Command cmd(Kind k,long id,long v,LocalDate d,Times t){return new Command(k,1,id,v,d,t,CopyMode.NONE);}
    private Plan plan(Command c,Snapshot s){return policy.plan(STAFF,c,s,NOW);}
    @Test void schT01T02BaseTodayAndFuturePlan(){
        for(LocalDate d:List.of(TODAY,NEXT)){var p=plan(cmd(Kind.BASE,0,0,d,NEW),empty());assertEquals(Result.CREATE_PLAN,p.result());assertEquals(1L,p.nextVersion());assertTrue(p.auditRequired());assertTrue(p.premises().warnings().isEmpty());}
    }
    @Test void schT03T07T13PastWritesDenied(){
        LocalDate d=TODAY.minusDays(1);var s=snap(normal(),List.of(base(1,d,OLD,1)),List.of(daily(1,d,OLD,1)),List.of());
        for(Kind k:Kind.values())for(long id:new long[]{0,1})assertEquals(Result.PAST_DATE,plan(cmd(k,id,id,d,NEW),s).result());
    }
    @Test void schT04T14DuplicateCreateNotUpsert(){
        var s=snap(normal(),List.of(base(1,TODAY,OLD,1)),List.of(daily(2,TODAY,OLD,1)),List.of());
        for(Kind k:Kind.values())assertEquals(Result.DATE_CONFLICT,plan(cmd(k,0,0,TODAY,OLD),s).result());
    }
    @Test void schT05T06T08T15EditVersionAndImmutableDate(){
        var s=snap(normal(),List.of(base(1,NEXT,OLD,4)),List.of(daily(1,NEXT,OLD,4)),List.of());
        for(Kind k:Kind.values()){var p=plan(cmd(k,1,4,NEXT,NEW),s);assertEquals(Result.UPDATE_PLAN,p.result());assertEquals(5L,p.nextVersion());assertEquals(OLD,p.before());assertEquals(Result.DATE_IMMUTABLE,plan(cmd(k,1,4,NEXT.plusDays(1),NEW),s).result());}
    }
    @Test void schT09PreviousBaseCopyIsStrictlyPreviousAndOptional(){
        var s=snap(normal(),List.of(base(1,TODAY,OLD,1),base(2,NEXT,NEW,1)),List.of(),List.of());
        assertEquals(Optional.of(OLD),policy.copyTimes(Kind.BASE,1,NEXT,s));assertTrue(policy.copyTimes(Kind.BASE,1,TODAY,s).isEmpty());
        var c=new Command(Kind.BASE,1,1,1,TODAY,OLD,CopyMode.PREVIOUS_BASE);assertEquals(Result.COPY_UNAVAILABLE,plan(c,s).result());
        var p=plan(new Command(Kind.BASE,1,2,1,NEXT,OLD,CopyMode.PREVIOUS_BASE),s);assertEquals(Result.UPDATE_PLAN,p.result());
    }
    @Test void schT16DailyCopyUsesBaseNotDailyAndRetainsNull(){
        var s=snap(normal(),List.of(base(1,TODAY,EMPTY,1)),List.of(daily(1,TODAY,OLD,1)),List.of());
        assertEquals(Optional.of(EMPTY),policy.copyTimes(Kind.DAILY,1,TODAY,s));
        var p=plan(new Command(Kind.DAILY,1,1,1,TODAY,EMPTY,CopyMode.EFFECTIVE_BASE),s);assertEquals(Result.UPDATE_PLAN,p.result());assertEquals(Kind.DAILY,p.premises().command().kind());assertTrue(policy.copyTimes(Kind.DAILY,1,TODAY,empty()).isEmpty());
    }
    @Test void schT11T12DailyCreatePlans(){
        for(LocalDate d:List.of(TODAY,NEXT))assertEquals(Result.CREATE_PLAN,plan(cmd(Kind.DAILY,0,0,d,NEW),empty()).result());
    }
    @Test void schT26T27StateSeparateFromQrEligibility(){
        for(UserStatus st:UserStatus.values()){var u=user(st,TODAY,null,1);var p=plan(cmd(Kind.BASE,0,0,TODAY,NEW),snap(u,List.of(),List.of(),List.of()));assertEquals(st==UserStatus.ACTIVE||st==UserStatus.SUSPENDED?Result.CREATE_PLAN:Result.READ_ONLY,p.result());}
    }
    @Test void schT28T29T30T31EnrollmentInclusiveAndFutureStart(){
        var u=user(UserStatus.ACTIVE,TODAY.plusDays(1),NEXT,1);var s=snap(u,List.of(),List.of(),List.of());
        assertEquals(Result.OUTSIDE_ENROLLMENT,plan(cmd(Kind.BASE,0,0,TODAY,OLD),s).result());assertEquals(Result.OUTSIDE_ENROLLMENT,plan(cmd(Kind.DAILY,0,0,NEXT.plusDays(1),OLD),s).result());
        for(var d:List.of(TODAY.plusDays(1),NEXT))assertEquals(Result.CREATE_PLAN,plan(cmd(Kind.BASE,0,0,d,OLD),s).result());
    }
    @Test void schT37T38SameTimeWarnsAndNullsPreserved(){
        for(Times t:List.of(EMPTY,new Times(null,OLD.end()),new Times(OLD.start(),null))){var p=plan(cmd(Kind.DAILY,0,0,TODAY,t),empty());assertEquals(Result.CREATE_PLAN,p.result());assertEquals(t,p.premises().command().times());assertTrue(p.premises().warnings().isEmpty());}
        var p=plan(cmd(Kind.BASE,0,0,TODAY,new Times(OLD.start(),OLD.start())),empty());assertEquals(Set.of(Warning.SAME_TIME),p.premises().warnings());
    }
    @Test void schT33T36InputRangeAndInvalidIds(){
        assertEquals(Result.CREATE_PLAN,plan(cmd(Kind.BASE,0,0,TODAY,new Times(LocalTime.MIDNIGHT,LocalTime.of(23,59))),empty()).result());
        for(Times t:List.of(new Times(OLD.end(),OLD.start()),new Times(LocalTime.of(9,0,1),null)))assertEquals(Result.INVALID_INPUT,plan(cmd(Kind.BASE,0,0,TODAY,t),empty()).result());
        assertEquals(Result.INVALID_INPUT,plan(cmd(Kind.BASE,0,1,TODAY,OLD),empty()).result());assertEquals(Result.INVALID_INPUT,plan(cmd(Kind.BASE,0,0,LocalDate.MAX,OLD),empty()).result());
    }
    @Test void schT39T42VersionBeforeNoChangeAndAudit(){
        var s=snap(normal(),List.of(base(1,TODAY,OLD,3)),List.of(),List.of(att(1,TODAY,1,false)));
        assertEquals(Result.VERSION_CONFLICT,plan(cmd(Kind.BASE,1,2,TODAY,OLD),s).result());var p=plan(cmd(Kind.BASE,1,3,TODAY,OLD),s);assertEquals(Result.UNCHANGED_PLAN,p.result());assertEquals(3L,p.nextVersion());assertTrue(p.auditRequired());assertTrue(p.premises().warnings().isEmpty());
    }
    @Test void schT54T55T56ImpactHalfOpenAndDailyOverride(){
        var a=List.of(att(1,TODAY,1,false),att(2,TODAY.plusDays(1),1,false),att(3,NEXT,1,false),att(4,TODAY,1,true),att(5,TODAY.minusDays(1),1,false));
        var s=snap(normal(),List.of(base(1,TODAY,OLD,1),base(2,NEXT,OLD,1)),List.of(daily(1,TODAY.plusDays(1),EMPTY,1)),a);
        var p=plan(cmd(Kind.BASE,1,1,TODAY,NEW),s);var i=p.premises().impact();assertEquals(NEXT,i.nextBaseExclusive());assertEquals(List.of(TODAY.plusDays(1)),i.dailyOverrides());assertEquals(List.of(a.get(0)),i.activeAffected());assertEquals(List.of(a.get(3)),i.deletedAffected());assertEquals(Set.of(Warning.ATTENDANCE_EXISTS),p.premises().warnings());assertEquals(a,s.attendance());
    }
    @Test void schT54NoNextBaseAndUnchangedResolution(){
        var s=snap(normal(),List.of(base(1,TODAY.minusDays(1),OLD,1)),List.of(),List.of(att(1,LocalDate.of(9999,12,31),1,false)));
        var same=plan(cmd(Kind.BASE,0,0,TODAY,OLD),s);assertNull(same.premises().impact().nextBaseExclusive());assertTrue(same.premises().impact().activeAffected().isEmpty());
        var changed=plan(cmd(Kind.BASE,0,0,TODAY,NEW),s);assertEquals(s.attendance(),changed.premises().impact().activeAffected());
    }
    @Test void schT55DailySourceChangeEvenEqualTimesWarns(){
        var s=snap(normal(),List.of(base(1,TODAY,OLD,1)),List.of(),List.of(att(1,TODAY,1,false),att(2,NEXT,1,false)));
        var p=plan(cmd(Kind.DAILY,0,0,TODAY,OLD),s);assertEquals(List.of(s.attendance().get(0)),p.premises().impact().activeAffected());assertEquals(Set.of(Warning.ATTENDANCE_EXISTS),p.premises().warnings());
    }
    @Test void schT46MidnightAndClockRegression(){
        var c=cmd(Kind.BASE,0,0,TODAY,NEW);var p=policy.plan(STAFF,c,empty(),Instant.parse("2026-12-15T14:59:59Z"));assertTrue(p.planned());
        assertEquals(Recheck.REJECTED,policy.recheck(p,STAFF,c,empty(),Instant.parse("2026-12-15T15:00:00Z")));assertEquals(Recheck.CLOCK_REGRESSION,policy.recheck(p,STAFF,c,empty(),NOW));
    }
    @Test void schT47StateChangeRequiresRecheck(){
        var c=cmd(Kind.BASE,0,0,TODAY,NEW);var p=plan(c,empty());var terminal=user(UserStatus.ENDED,TODAY.minusDays(10),null,2);assertEquals(Recheck.REJECTED,policy.recheck(p,STAFF,c,snap(terminal,List.of(),List.of(),List.of()),NOW));
        var suspended=user(UserStatus.SUSPENDED,TODAY.minusDays(10),null,2);assertEquals(Recheck.RECONFIRM,policy.recheck(p,STAFF,c,snap(suspended,List.of(),List.of(),List.of()),NOW));
    }
    @Test void schT48NewAttendanceNextScheduleOrVersionRequiresReconfirmation(){
        var c=cmd(Kind.BASE,0,0,TODAY,NEW);var p=plan(c,empty());assertEquals(Recheck.SAME_PREMISES,policy.recheck(p,STAFF,c,empty(),NOW.plusSeconds(1)));
        assertEquals(Recheck.RECONFIRM,policy.recheck(p,STAFF,c,snap(normal(),List.of(),List.of(),List.of(att(1,TODAY,1,false))),NOW));
        assertEquals(Recheck.RECONFIRM,policy.recheck(p,STAFF,c,snap(normal(),List.of(base(1,NEXT,OLD,1)),List.of(),List.of()),NOW));
        var s=snap(normal(),List.of(),List.of(),List.of(att(1,TODAY,1,false)));var a=plan(c,s);assertEquals(Recheck.RECONFIRM,policy.recheck(a,STAFF,c,snap(normal(),List.of(),List.of(),List.of(att(1,TODAY,2,false))),NOW));
    }
    @Test void schT48CopySourceChangeAndCanonicalOrder(){
        var b1=base(1,TODAY,OLD,1);var b2=base(2,NEXT,NEW,1);var s=snap(normal(),List.of(b1,b2),List.of(),List.of());var c=new Command(Kind.BASE,1,2,1,NEXT,OLD,CopyMode.PREVIOUS_BASE);var p=plan(c,s);
        assertEquals(Recheck.SAME_PREMISES,policy.recheck(p,STAFF,c,snap(normal(),List.of(b2,b1),List.of(),List.of()),NOW));assertEquals(Recheck.RECONFIRM,policy.recheck(p,STAFF,c,snap(normal(),List.of(base(1,TODAY,OLD,2),b2),List.of(),List.of()),NOW));assertEquals(Result.COPY_CHANGED,plan(c,snap(normal(),List.of(base(1,TODAY,NEW,2),b2),List.of(),List.of())).result());
    }
    @Test void schT49T50T51ActorAndCommandBound(){
        var c=cmd(Kind.DAILY,0,0,TODAY,NEW);var p=plan(c,empty());assertEquals(Result.DENIED,policy.plan(null,c,empty(),NOW).result());assertEquals(Result.DENIED,policy.plan(new StaffPrincipal(1,StaffRole.ADMIN,1,true),c,empty(),NOW).result());assertEquals(Result.CREATE_PLAN,policy.plan(new StaffPrincipal(2,StaffRole.ADMIN,1,false),c,empty(),NOW).result());assertEquals(Recheck.RECONFIRM,policy.recheck(p,new StaffPrincipal(1,StaffRole.STAFF,2,false),c,empty(),NOW));assertEquals(Recheck.RECONFIRM,policy.recheck(p,STAFF,cmd(Kind.DAILY,0,0,TODAY,OLD),empty(),NOW));
    }
    @Test void supplementalMalformedSnapshotRejectedEvenForNoChange(){
        var c=cmd(Kind.BASE,1,1,TODAY,OLD);var b=base(1,TODAY,OLD,1);assertEquals(Result.INCONSISTENT_STATE,plan(c,snap(normal(),List.of(b,base(2,TODAY,OLD,1)),List.of(),List.of())).result());assertEquals(Result.INCONSISTENT_STATE,plan(c,new Snapshot(normal(),null,List.of(b),List.of(),List.of())).result());assertEquals(Result.INCONSISTENT_STATE,plan(c,snap(normal(),List.of(b),List.of(),List.of(att(1,TODAY,1,false),att(2,TODAY,1,false)))).result());
    }
    @Test void supplementalFutureTimestampsOverflowAndNotFound(){
        var c=cmd(Kind.BASE,1,1,TODAY,OLD);assertEquals(Result.NOT_FOUND,plan(c,empty()).result());assertEquals(Result.NOT_FOUND,plan(c,new Snapshot(null,null,List.of(),List.of(),List.of())).result());var b=new BaseSchedule(1,1,TODAY,OLD.start(),OLD.end(),1,1,0,NOW.toEpochMilli()+1);assertEquals(Result.CLOCK_REGRESSION,plan(c,snap(normal(),List.of(b),List.of(),List.of())).result());assertEquals(Result.VERSION_OVERFLOW,plan(cmd(Kind.BASE,1,Long.MAX_VALUE,TODAY,NEW),snap(normal(),List.of(base(1,TODAY,OLD,Long.MAX_VALUE)),List.of(),List.of())).result());
    }
}
