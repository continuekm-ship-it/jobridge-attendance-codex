package jp.jobridge.attendance.service;

import java.util.*;
import java.util.concurrent.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.service.AttendanceChangePolicyTests.*;
import static org.junit.jupiter.api.Assertions.*;

class AttendanceConfirmationStoreTests {
    static final class F{
        final AttendanceServiceTests.F f=new AttendanceServiceTests.F();final AttendanceConfirmationStore store=f.sessions.attendanceTokens(f.h,STAFF,Permission.REGISTER_ATTENDANCE);
        final Command c=create();final Plan plan=plan(STAFF,c,empty());
        Preview issue(){return store.issue(f.h,STAFF,plan);}AttendanceConfirmationStore.Decision act(String t,boolean confirm){return store.act(f.h,STAFF,t,c,confirm);}
    }
    @Test void atdT15ConfirmationThenClaim(){var f=new F();var c=create(DAY,AttendanceType.ONSITE,minute("09:00"),minute("09:00"));var p=f.store.issue(f.f.h,STAFF,plan(STAFF,c,empty()));assertEquals(Status.CONFIRMATION_REQUIRED,p.status());assertEquals(Status.CONFIRMATION_REQUIRED,f.store.act(f.f.h,STAFF,p.token(),c,false).status());assertEquals(Status.CONFIRMED,f.store.act(f.f.h,STAFF,p.token(),c,true).status());assertNotNull(f.store.act(f.f.h,STAFF,p.token(),c,false).claim());}
    @Test void bindingToHandleActorAndAuthVersion(){var f=new F();var p=f.issue();assertEquals(Status.DENIED,f.store.act(f.f.sessions.open(STAFF),STAFF,p.token(),f.c,false).status());assertEquals(Status.DENIED,f.store.act(f.f.h,ADMIN,p.token(),f.c,false).status());assertEquals(Status.DENIED,f.store.act(f.f.h,new StaffPrincipal(1,StaffRole.STAFF,2,false),p.token(),f.c,false).status());assertNotNull(f.act(p.token(),false).claim());}
    @Test void atdT42T62DifferentCommand(){var f=new F();var p=f.issue();var other=new Command(Operation.CREATE,1,DAY,0,0,f.c.input(),"different");assertEquals(Status.TOKEN_MISMATCH,f.store.act(f.f.h,STAFF,p.token(),other,false).status());assertEquals(Status.TOKEN_MISMATCH,f.store.act(f.f.h,STAFF,p.token(),create(DAY.minusDays(1),AttendanceType.ONSITE,minute("09:00"),REMOVE),false).status());assertEquals(Status.TOKEN_REJECTED,f.act("not-a-token",false).status());assertNotNull(f.act(p.token(),false).claim());}
    @Test void exactExpiryBoundary(){var f=new F();var p=f.issue();f.f.clock.n=NOW.plusSeconds(599);assertNotNull(f.f.sessions.validate(f.f.h,STAFF,true));assertEquals(Status.CONFIRMED,f.act(p.token(),true).status());f.f.clock.n=NOW.plusSeconds(600);assertEquals(Status.TOKEN_REJECTED,f.act(p.token(),false).status());}
    @Test void boundedTenEntries(){var f=new F();Set<String> tokens=new HashSet<>();for(int i=0;i<10;i++){var p=f.issue();assertEquals(Status.READY,p.status());assertTrue(tokens.add(p.token()));}assertEquals(Status.LIMIT_REACHED,f.issue().status());f.f.clock.n=NOW.plusSeconds(599);assertNotNull(f.f.sessions.validate(f.f.h,STAFF,true));f.f.clock.n=NOW.plusSeconds(600);assertEquals(Status.READY,f.issue().status());}
    @Test void atdT63ConcurrentClaims() throws Exception {var f=new F();var p=f.issue();try(var pool=Executors.newFixedThreadPool(2)){var start=new CountDownLatch(1);var a=pool.submit(()->{start.await();return f.act(p.token(),false);});var b=pool.submit(()->{start.await();return f.act(p.token(),false);});start.countDown();var x=a.get(3,TimeUnit.SECONDS);var y=b.get(3,TimeUnit.SECONDS);assertEquals(Set.of(Status.READY,Status.IN_PROGRESS),Set.of(x.status(),y.status()));assertTrue((x.claim()==null)!=(y.claim()==null));}}
    @Test void replayReturnsOutcomeOnly(){var f=new F();var p=f.issue();var d=f.act(p.token(),false);var m=new Mutation(Status.CREATED,101L,1L);assertTrue(f.store.finish(d.claim(),m,true));var replay=f.act(p.token(),false);assertEquals(m,replay.outcome());assertNull(replay.claim());}
    @Test void atdT69ClockRegressionAndInvalidation(){var f=new F();var p=f.issue();f.f.clock.n=NOW.minusSeconds(1);assertEquals(Status.CLOCK_INVALID,f.act(p.token(),false).status());assertFalse(f.f.sessions.hasLiveHandle(f.f.h,STAFF));var g=new F();var q=g.issue();g.f.sessions.invalidate(g.f.h);assertEquals(Status.DENIED,g.act(q.token(),false).status());}
    @Test void atdT68UnknownRevokesHandle(){var f=new F();var p=f.issue();var d=f.act(p.token(),false);f.store.uncertain(d.claim());assertFalse(f.f.sessions.hasLiveHandle(f.f.h,STAFF));assertEquals(Status.TOKEN_REJECTED,f.act(p.token(),false).status());assertFalse(f.store.finish(d.claim(),new Mutation(Status.CREATED,101L,1L),true));}
}
