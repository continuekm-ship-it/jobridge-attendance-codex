package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.*;
import jp.jobridge.attendance.repository.AttendanceQueryRepository.*;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.service.AttendanceQueryAssemblerTests.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceQueryServiceTests {
    static final class MutableClock extends Clock {
        Instant now=NOW;public Instant instant(){return now;}public ZoneId getZone(){return JST;}public Clock withZone(ZoneId zone){return Clock.fixed(now,zone);}
        void advance(long s){now=now.plusSeconds(s);}
    }
    static final class Staff implements StaffRepository {
        final StaffPrincipal principal;boolean active=true;long auth=1;
        Staff(StaffPrincipal p){principal=p;}
        public Optional<StaffAccount> findById(long id){return id==principal.staffId()?Optional.of(new StaffAccount(id,"fictional","架空職員","synthetic-hash",principal.role(),active,principal.mustChangePassword(),0,null,auth,1,0,0)):Optional.empty();}
        public Optional<StaffAccount> findByLoginId(String login){return Optional.empty();}
        public List<StaffSummary> findAllSummaries(){return List.of();}
    }
    static final class Fake implements AttendanceQueryRepository {
        List<Candidate> data=List.of();Status status=Status.READY;long past=0;int calls;boolean swallow;Runnable after=()->{};
        public Status search(StaffPrincipal a,AttendanceQueryCondition q,LocalDate d,Instant n,Consumer<Candidate> sink){calls++;emit(sink);return status;}
        public DashboardRead dashboard(StaffPrincipal a,LocalDate d,Instant n,Consumer<Candidate> sink){calls++;emit(sink);return new DashboardRead(status,status==Status.READY?past:null);}
        void emit(Consumer<Candidate> sink){for(var c:data){try{sink.accept(c);}catch(RuntimeException e){if(!swallow)throw e;}}after.run();}
    }
    static final class F {
        final MutableClock clock=new MutableClock();final StaffPrincipal actor;final Staff staff;final SessionService sessions;final SessionService.Handle handle;final Fake repo=new Fake();final AttendanceQueryService service;
        F(){this(new StaffPrincipal(1,StaffRole.STAFF,1,false));}
        F(StaffPrincipal a){actor=a;staff=new Staff(a);sessions=new SessionService(staff,clock);handle=sessions.open(a);service=new AttendanceQueryService(repo,sessions,clock);}
        jp.jobridge.attendance.dto.AttendanceSearchPage search(){return service.search(handle,actor,AttendanceQueryCondition.day(DAY,1));}
        jp.jobridge.attendance.dto.DashboardSnapshot dashboard(){return service.getDashboard(handle,actor);}
    }
    @Test void imp06T01JstReference(){var f=new F();f.clock.now=Instant.parse("2026-12-15T15:01:00Z");var d=f.service.getDashboard(f.sessions.open(f.actor),f.actor);assertEquals(Status.READY,d.status());assertEquals(DAY.plusDays(1),d.referenceDate());assertEquals(f.clock.now,d.asOf());}
    @Test void imp06T07ZeroNotFailure(){var f=new F();assertEquals(Status.READY,f.search().status());assertEquals(0,f.search().total());f.repo.status=Status.UNAVAILABLE;assertEquals(Status.UNAVAILABLE,f.search().status());assertNull(f.search().dayCounts());assertNull(f.dashboard().counts());}
    @Test void imp06T19T20DashboardSeparatePastWarning(){var f=new F();f.repo.data=List.of(current(1,row(1,1,DAY,AttendanceType.ONSITE,false,false,true)));f.repo.past=7;var d=f.dashboard();assertEquals(1,d.counts().onsite());assertEquals(0,d.counts().endMissing());assertEquals(7L,d.pastIncompleteCount().longValue());f.repo.past=6;assertEquals(6L,f.dashboard().pastIncompleteCount().longValue());assertEquals(2,f.repo.calls);}
    @Test void incompleteUsesAllPastMode(){var f=new F();var old=DAY.minusDays(90);f.repo.data=List.of(candidate(user(1,null,UserStatus.ACTIVE),old,List.of(),row(1,1,old,AttendanceType.ONSITE,false,false,true)));var r=f.service.findIncomplete(f.handle,f.actor,null,1);assertEquals(Status.READY,r.status());assertEquals(old,r.rows().getFirst().date());}
    @Test void imp06T23InvalidInputNoRead(){var f=new F();assertEquals(Status.INPUT_INVALID,f.service.search(f.handle,f.actor,null).status());assertEquals(Status.INPUT_INVALID,f.service.search(f.handle,f.actor,AttendanceQueryCondition.day(DAY.plusDays(1),1)).status());assertEquals(Status.INPUT_INVALID,f.service.findIncomplete(f.handle,f.actor,null,0).status());assertEquals(0,f.repo.calls);}
    @Test void imp06T39SingleCallAndCounts(){var f=new F();f.repo.data=List.of(current(1),current(2));var p=f.search();assertEquals(2,p.total());assertEquals(2,p.dayCounts().target());assertEquals(2,p.dayCounts().unconfirmed());assertEquals(1,f.repo.calls);}
    @Test void partialFailureNeverPublishesRows(){var f=new F();f.repo.data=List.of(current(1));f.repo.status=Status.UNAVAILABLE;var p=f.search();assertEquals(Status.UNAVAILABLE,p.status());assertTrue(p.rows().isEmpty());assertNull(p.asOf());assertNull(f.dashboard().pastIncompleteCount());}
    @Test void repositoryExceptionNeverPublishesRows(){var f=new F();f.repo.data=List.of(current(1));f.repo.after=()->{throw new IllegalStateException("fictional");};assertEquals(Status.INTERNAL_ERROR,f.search().status());assertNull(f.dashboard().counts());}
    @Test void swallowedInvalidCandidateStillFails(){var f=new F();f.repo.data=List.of(current(1),current(1));f.repo.swallow=true;assertEquals(Status.INTERNAL_ERROR,f.search().status());assertEquals(Status.INTERNAL_ERROR,f.dashboard().status());}
    @Test void imp06T48T49PollingDoesNotExtend(){var f=new F();f.clock.advance(540);assertEquals(Status.READY,f.dashboard().status());assertTrue(f.sessions.validate(f.handle,f.actor,false).warning());f.clock.advance(60);assertEquals(Status.DENIED,f.search().status());assertEquals(1,f.repo.calls);}
    @Test void imp06T49AbsoluteLimit(){var f=new F();for(int i=0;i<86;i++){f.clock.advance(500);assertNotNull(f.sessions.validate(f.handle,f.actor,true));}f.clock.advance(200);assertEquals(Status.DENIED,f.dashboard().status());assertEquals(0,f.repo.calls);}
    @Test void imp06T51BothStaffRoles(){for(var role:List.of(StaffRole.ADMIN,StaffRole.STAFF)){var f=new F(new StaffPrincipal(1,role,1,false));assertEquals(Status.READY,f.search().status());assertEquals(Status.READY,f.dashboard().status());}}
    @Test void imp06T52UnauthorizedAndForcedNoReads(){var f=new F();assertEquals(Status.DENIED,f.service.search(null,f.actor,AttendanceQueryCondition.day(DAY,1)).status());assertEquals(Status.DENIED,f.service.getDashboard(f.handle,null).status());var forced=new F(new StaffPrincipal(1,StaffRole.STAFF,1,true));assertEquals(Status.DENIED,forced.dashboard().status());assertEquals(0,forced.repo.calls);assertEquals(0,f.repo.calls);}
    @Test void imp06T50RevocationAfterRead(){var f=new F();f.repo.data=List.of(current(1));f.repo.after=()->f.staff.auth=2;var p=f.search();assertEquals(Status.DENIED,p.status());assertTrue(p.rows().isEmpty());assertNull(p.dayCounts());}
    @Test void disabledAfterReadDashboard(){var f=new F();f.repo.after=()->f.staff.active=false;assertEquals(Status.DENIED,f.dashboard().status());assertNull(f.dashboard().counts());}
    @Test void noRepositoryNoFallback(){var f=new F();var s=new AttendanceQueryService(null,f.sessions,f.clock);assertFalse(s.available());assertEquals(Status.UNAVAILABLE,s.search(f.handle,f.actor,AttendanceQueryCondition.day(DAY,1)).status());assertEquals(Status.UNAVAILABLE,s.getDashboard(f.handle,f.actor).status());assertEquals(0,f.repo.calls);}
    @Test void invalidRepoStatusRejected(){var f=new F();f.repo.status=Status.CREATED;assertEquals(Status.INTERNAL_ERROR,f.search().status());assertEquals(Status.INTERNAL_ERROR,f.dashboard().status());}
}
