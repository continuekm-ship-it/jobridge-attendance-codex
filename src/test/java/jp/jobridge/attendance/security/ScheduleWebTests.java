package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import jp.jobridge.attendance.dto.ScheduleManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.*;
import jp.jobridge.attendance.repository.ScheduleRepository.*;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.HASH;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real Service, templates and filter chain. Plain synthetic repository; no Mockito restubbing. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(ScheduleWebTests.Fixtures.class)
class ScheduleWebTests {
    @Autowired MockMvc mvc; @Autowired Fixture staff; @Autowired MutableClock clock;
    @Autowired SessionService sessions; @Autowired Fake repo;
    private LocalDate today(){return LocalDate.ofInstant(clock.instant(),ZoneId.of("Asia/Tokyo"));}
    private static final Times OLD_TIMES=new Times(LocalTime.of(9,0),LocalTime.of(15,0));
    @BeforeEach void setup(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;staff.attempts=new LoginAttemptState(0,null);staff.hash=HASH;staff.transactionFailure=null;repo.reset(today());}
    private MockHttpSession session(){var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    private static String html(MvcResult r)throws Exception{return r.getResponse().getContentAsString(StandardCharsets.UTF_8);}
    private MockHttpServletRequestBuilder getView(MockHttpSession s,String path,LocalDate date){return get(path).session(s).param("userId","1").param("date",date.toString());}
    private MockHttpServletRequestBuilder write(MockHttpSession s,String path,LocalDate d,String start,String end,String step,String token,String version,String copy){var q=post(path).session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED).with(csrf()).param("userId","1").param("date",d.toString()).param("start",start).param("end",end).param("copyMode",copy).param("step",step);if(token!=null)q.param("token",token);if(version!=null)q.param("version",version);return q;}
    private MockHttpServletRequestBuilder create(MockHttpSession s,String path,LocalDate d,String start,String end,String step,String token){return write(s,path,d,start,end,step,token,null,"NONE");}
    private String prepare(MockHttpSession s,String path,LocalDate d,String start,String end)throws Exception{return token(mvc.perform(create(s,path,d,start,end,"PREPARE",null)).andExpect(status().isOk()).andExpect(view().name("schedules/confirm")).andReturn());}
    private static String token(MvcResult r){String t=(String)r.getModelAndView().getModel().get("token");assertNotNull(t);return t;}
    @Test void schT60BaseCurrentFuturePastAndEscaping()throws Exception{repo.setBase(List.of(repo.base(1,today().minusDays(4),OLD_TIMES,1),repo.base(2,today().minusDays(1),OLD_TIMES,1),repo.base(3,today().plusDays(3),OLD_TIMES,1)));var r=mvc.perform(getView(session(),"/schedules",today())).andExpect(status().isOk()).andExpect(view().name("schedules/base")).andExpect(header().string("Cache-Control","no-store")).andReturn();String body=html(r);assertTrue(body.contains("将来予定"));assertTrue(body.contains("過去履歴"));assertTrue(body.contains("&lt;script&gt;"));assertFalse(body.contains("<script>"));assertTrue(body.contains("name=\"_csrf\""));assertTrue(body.contains(today().plusDays(3).toString()));}
    @Test void schT60DailyMonthAndSourceWithNullPriority()throws Exception{repo.setBase(List.of(repo.base(1,today().minusDays(1),OLD_TIMES,1)));repo.setDaily(List.of(repo.daily(7,today(),new Times(null,null),1)));var r=mvc.perform(getView(session(),"/schedules/daily",today()).param("month",YearMonth.from(today()).toString())).andExpect(status().isOk()).andExpect(view().name("schedules/daily")).andReturn();var v=(jp.jobridge.attendance.dto.ScheduleManagementResult.DailyView)r.getModelAndView().getModel().get("dailyView");assertEquals(ScheduleSource.DAILY,v.resolved().source());assertNull(v.resolved().startTime());assertTrue(html(r).contains("DAILY"));}
    @Test void schT60BaseAndUnsetSource()throws Exception{var s=session();var r=mvc.perform(getView(s,"/schedules/daily",today())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("UNSET"));repo.setBase(List.of(repo.base(1,today().minusDays(1),OLD_TIMES,1)));r=mvc.perform(getView(s,"/schedules/daily",today())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("BASE"));}
    @Test void schT03T13PastWritesRejected()throws Exception{for(String path:List.of("/schedules","/schedules/daily")){var s=session();mvc.perform(create(s,path,today().minusDays(1),"09:00","15:00","PREPARE",null)).andExpect(status().isBadRequest());}assertEquals(0,repo.calls.get());}
    @Test void schT08ImmutableEditDateAndVersion()throws Exception{repo.setBase(List.of(repo.base(7,today(),OLD_TIMES,2)));var s=session();mvc.perform(write(s,"/schedules/7",today().plusDays(1),"10:00","16:00","PREPARE",null,"2","NONE")).andExpect(status().isConflict());mvc.perform(write(s,"/schedules/7",today(),"10:00","16:00","PREPARE",null,"1","NONE")).andExpect(status().isConflict());assertEquals(0,repo.calls.get());}
    @Test void schT09CopyPreviousBaseWithoutWrite()throws Exception{repo.setBase(List.of(repo.base(1,today().minusDays(1),OLD_TIMES,1),repo.base(2,today().plusDays(1),new Times(LocalTime.of(10,0),LocalTime.of(16,0)),1)));var r=mvc.perform(getView(session(),"/schedules",today().plusDays(1)).param("editId","2").param("copy","1")).andExpect(status().isOk()).andReturn();assertEquals("09:00",r.getModelAndView().getModel().get("startText"));assertEquals(CopyMode.PREVIOUS_BASE,((Command)r.getModelAndView().getModel().get("command")).copyMode());assertEquals(0,repo.calls.get());}
    @Test void schT16CopyDailyBaseNotDaily()throws Exception{repo.setBase(List.of(repo.base(1,today().minusDays(1),OLD_TIMES,1)));repo.setDaily(List.of(repo.daily(7,today(),new Times(null,null),1)));var r=mvc.perform(getView(session(),"/schedules/daily",today()).param("editId","7").param("copy","1")).andExpect(status().isOk()).andReturn();assertEquals("09:00",r.getModelAndView().getModel().get("startText"));assertEquals(0,repo.calls.get());}
    @Test void schT09CopyUnavailableClosed()throws Exception{repo.setBase(List.of(repo.base(2,today().plusDays(1),OLD_TIMES,1)));mvc.perform(getView(session(),"/schedules",today().plusDays(1)).param("editId","2").param("copy","1")).andExpect(status().isConflict());assertEquals(0,repo.calls.get());}
    @Test void schT17PhysicalDeleteAndExtraRoutesDenied()throws Exception{var s=session();mvc.perform(delete("/schedules/7").session(s).with(csrf())).andExpect(status().isForbidden());mvc.perform(get("/schedules/resolve").session(s)).andExpect(status().isForbidden());mvc.perform(put("/schedules/daily/7").session(s).with(csrf())).andExpect(status().isForbidden());assertEquals(0,repo.calls.get());}
    @Test void schT27EndedReadOnlyAndWriteDenied()throws Exception{repo.setUser(UserStatus.ENDED);var s=session();var r=mvc.perform(getView(s,"/schedules",today())).andExpect(status().isOk()).andReturn();assertFalse((Boolean)r.getModelAndView().getModel().get("editable"));mvc.perform(create(s,"/schedules",today(),"09:00","15:00","PREPARE",null)).andExpect(status().isConflict());assertEquals(0,repo.calls.get());}
    @Test void schT35StrictTimesAndRange()throws Exception{var s=session();for(String bad:List.of("09:00:00","9:00","24:00","12:60","-01:00"," "))mvc.perform(create(s,"/schedules",today(),bad,"15:00","PREPARE",null)).andExpect(status().isBadRequest());mvc.perform(create(s,"/schedules",today(),"16:00","15:00","PREPARE",null)).andExpect(status().isBadRequest());assertEquals(0,repo.calls.get());}
    @Test void schT37WarningBeforeConfirmationAndPrg()throws Exception{var s=session();String t=prepare(s,"/schedules/daily",today(),"12:00","12:00");mvc.perform(create(s,"/schedules/daily",today(),"12:00","12:00","SUBMIT",t)).andExpect(status().isConflict());assertEquals(0,repo.calls.get());mvc.perform(create(s,"/schedules/daily",today(),"12:00","12:00","CONFIRM",t)).andExpect(status().isOk()).andExpect(model().attribute("nextStep","SUBMIT"));assertEquals(0,repo.calls.get());mvc.perform(create(s,"/schedules/daily",today(),"12:00","12:00","SUBMIT",t)).andExpect(status().isSeeOther()).andExpect(header().string("Location","/schedules/daily?userId=1&date="+today()));assertEquals(1,repo.calls.get());}
    @Test void schT40ReplayOneWrite()throws Exception{var s=session();String t=prepare(s,"/schedules",today(),"09:00","15:00");for(int i=0;i<2;i++)mvc.perform(create(s,"/schedules",today(),"09:00","15:00","SUBMIT",t)).andExpect(status().isSeeOther());assertEquals(1,repo.calls.get());}
    @Test void schT38BlankTimesRemainNull()throws Exception{var s=session();String t=prepare(s,"/schedules/daily",today(),"","15:00");mvc.perform(create(s,"/schedules/daily",today(),"","15:00","SUBMIT",t)).andExpect(status().isSeeOther());assertNull(repo.applied.premises().command().times().start());}
    @Test void schT49TamperedTokenInputsAndOtherSession()throws Exception{var s=session();String t=prepare(s,"/schedules",today(),"09:00","15:00");mvc.perform(create(s,"/schedules",today(),"10:00","15:00","SUBMIT",t)).andExpect(status().isConflict());mvc.perform(create(s,"/schedules/daily",today(),"09:00","15:00","SUBMIT",t)).andExpect(status().isConflict());mvc.perform(create(session(),"/schedules",today(),"09:00","15:00","SUBMIT",t)).andExpect(status().isConflict());assertEquals(0,repo.calls.get());}
    @Test void schT50StaffAdminAndRealLogin()throws Exception{mvc.perform(getView(session(),"/schedules",today())).andExpect(status().isOk());staff.role=StaffRole.ADMIN;var s=(MockHttpSession)mvc.perform(post("/login").with(csrf()).param("loginId","fictional").param("password",OLD)).andExpect(status().isSeeOther()).andReturn().getRequest().getSession(false);mvc.perform(getView(s,"/schedules/daily",today())).andExpect(status().isOk());}
    @Test void schT51AnonymousTerminalForcedAndExpired()throws Exception{mvc.perform(get("/schedules").param("userId","1")).andExpect(status().isUnauthorized());var term=UsernamePasswordAuthenticationToken.authenticated("synthetic-terminal",null,List.of(new SimpleGrantedAuthority("ROLE_TERMINAL")));mvc.perform(get("/schedules").with(authentication(term)).param("userId","1")).andExpect(status().isForbidden());staff.forced=true;mvc.perform(getView(session(),"/schedules",today())).andExpect(status().isForbidden());staff.forced=false;var s=session();staff.authVersion++;mvc.perform(getView(s,"/schedules",today())).andExpect(status().isUnauthorized());assertEquals(0,repo.calls.get());}
    @Test void schT52MissingAndInvalidCsrf()throws Exception{var s=session();mvc.perform(post("/schedules").session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED)).andExpect(status().isForbidden());mvc.perform(post("/schedules/daily").session(s).with(csrf().useInvalidToken())).andExpect(status().isForbidden());assertEquals(0,repo.calls.get());}
    @Test void schT53UnknownDuplicateQueryAndInjectionDenied()throws Exception{var s=session();mvc.perform(get("/schedules").session(s).param("userId","1 OR 1=1")).andExpect(status().isBadRequest());mvc.perform(getView(s,"/schedules",today()).param("userId","2")).andExpect(status().isBadRequest());mvc.perform(create(s,"/schedules",today(),"09:00","15:00","PREPARE",null).param("staffId","9")).andExpect(status().isBadRequest());mvc.perform(create(s,"/schedules",today(),"09:00","15:00","PREPARE",null).queryParam("x","1")).andExpect(status().isBadRequest());assertEquals(0,repo.calls.get());}
    @Test void schT54T55ImpactShownBeforeSave()throws Exception{repo.setAttendance(List.of(new AttendanceRef(9,1,today(),1,false,0)));repo.setBase(List.of(repo.base(4,today().plusDays(5),OLD_TIMES,1)));var r=mvc.perform(create(session(),"/schedules",today(),"10:00","16:00","PREPARE",null)).andExpect(status().isOk()).andExpect(model().attribute("nextStep","CONFIRM")).andReturn();String body=html(r);assertTrue(body.contains(today().plusDays(5).toString()));assertTrue(body.contains("登録済み勤怠"));assertEquals(0,repo.calls.get());}
    @Test void supplementalUnknownClosesHttpSessionAndNoRetry()throws Exception{var s=session();String t=prepare(s,"/schedules",today(),"09:00","15:00");repo.unknown=true;var r=mvc.perform(create(s,"/schedules",today(),"09:00","15:00","SUBMIT",t)).andExpect(status().isServiceUnavailable()).andReturn();assertTrue(s.isInvalid());assertFalse(html(r).contains(t));assertTrue(html(r).contains("再操作せず"));assertEquals(1,repo.calls.get());}
    @Test void supplementalReconfirmOnChangedPremises()throws Exception{var s=session();String t=prepare(s,"/schedules",today(),"09:00","15:00");repo.setAttendance(List.of(new AttendanceRef(9,1,today(),1,false,0)));mvc.perform(create(s,"/schedules",today(),"09:00","15:00","SUBMIT",t)).andExpect(status().isConflict());assertEquals(0,repo.writes.get());}
    @Test void supplementalEditSuccessAndPrg()throws Exception{repo.setDaily(List.of(repo.daily(7,today(),OLD_TIMES,2)));var s=session();var r=mvc.perform(write(s,"/schedules/daily/7",today(),"10:00","16:00","PREPARE",null,"2","NONE")).andExpect(status().isOk()).andReturn();mvc.perform(write(s,"/schedules/daily/7",today(),"10:00","16:00","SUBMIT",token(r),"2","NONE")).andExpect(status().isSeeOther());assertEquals(3L,repo.applied.nextVersion());}
    @Test void supplementalInvalidMonthAndOtherTargetNotFound()throws Exception{var s=session();mvc.perform(get("/schedules/daily").session(s).param("userId","1").param("month","2026-13")).andExpect(status().isBadRequest());mvc.perform(get("/schedules").session(s).param("userId","2")).andExpect(status().isNotFound());mvc.perform(getView(s,"/schedules",today()).param("editId","99")).andExpect(status().isNotFound());}
    @Test void supplementalUserDetailLinkOnlyWithRepository()throws Exception{var r=mvc.perform(get("/users/1").session(session())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("/schedules?userId=1"));assertTrue(html(r).contains("/schedules/daily?userId=1"));}

    @Test void supplementalCopyEditRequiresExistingAndPreservesMode()throws Exception{var s=session();repo.setBase(List.of(repo.base(1,today().minusDays(1),OLD_TIMES,1)));repo.setDaily(List.of(repo.daily(7,today(),new Times(null,null),1)));mvc.perform(getView(s,"/schedules/daily",today()).param("copy","1")).andExpect(status().isConflict());var r=mvc.perform(write(s,"/schedules/daily/7",today(),"09:00","15:00","PREPARE",null,"1","EFFECTIVE_BASE")).andExpect(status().isOk()).andReturn();mvc.perform(write(s,"/schedules/daily/7",today(),"09:00","15:00","SUBMIT",token(r),"1","EFFECTIVE_BASE")).andExpect(status().isSeeOther());assertEquals(CopyMode.EFFECTIVE_BASE,repo.applied.premises().command().copyMode());assertEquals(1,repo.writes.get());}
    @Test void supplementalMissingOrMalformedTokenRejected()throws Exception{var s=session();mvc.perform(create(s,"/schedules",today(),"09:00","15:00","SUBMIT",null)).andExpect(status().isConflict());mvc.perform(create(s,"/schedules",today(),"09:00","15:00","SUBMIT","bad")).andExpect(status().isConflict());assertEquals(0,repo.calls.get());}
    static final class Fake implements ScheduleRepository {
        Snapshot snapshot;LocalDate day;boolean unknown;Plan applied;final AtomicInteger calls=new AtomicInteger(),writes=new AtomicInteger();final Clock clock;
        Fake(Clock c){clock=c;}
        void reset(LocalDate d){day=d;unknown=false;applied=null;calls.set(0);writes.set(0);var u=new User(1,"架空<script>",null,d.minusDays(10),null,UserStatus.ACTIVE,1,0,0);snapshot=new Snapshot(u,history(u),List.of(),List.of(),List.of());}
        UserStatusHistory history(User u){return new UserStatusHistory(1,u.id(),day.minusDays(10),u.status(),u.enrollmentStartDate(),u.enrollmentEndDate(),1,0);}
        BaseSchedule base(long id,LocalDate d,Times t,long v){return new BaseSchedule(id,1,d,t.start(),t.end(),1,v,0,0);}
        DailySchedule daily(long id,LocalDate d,Times t,long v){return new DailySchedule(id,1,d,t.start(),t.end(),1,v,0,0);}
        void setBase(List<BaseSchedule> b){snapshot=new Snapshot(snapshot.user(),snapshot.latest(),b,snapshot.dailies(),snapshot.attendance());}
        void setDaily(List<DailySchedule> d){snapshot=new Snapshot(snapshot.user(),snapshot.latest(),snapshot.bases(),d,snapshot.attendance());}
        void setAttendance(List<AttendanceRef> a){snapshot=new Snapshot(snapshot.user(),snapshot.latest(),snapshot.bases(),snapshot.dailies(),a);}
        void setUser(UserStatus status){var u=new User(1,snapshot.user().name(),null,day.minusDays(10),null,status,2,0,0);snapshot=new Snapshot(u,history(u),snapshot.bases(),snapshot.dailies(),snapshot.attendance());}
        public Read read(StaffPrincipal a,long id,Instant n){return id==1?new Read(Status.READY,snapshot):new Read(Status.NOT_FOUND,null);}
        public WriteResult change(StaffPrincipal a,Command c,Instant n,String address,WriteGuard guard){calls.incrementAndGet();if(unknown)throw new IllegalStateException("synthetic-confidential");var g=guard.recheck(snapshot,clock.instant());if(g.status()!=Status.READY)return WriteResult.of(g.status());applied=g.plan();if(applied.result()!=Result.UNCHANGED_PLAN)writes.incrementAndGet();return new WriteResult(switch(applied.result()){case CREATE_PLAN->Status.CREATED;case UPDATE_PLAN->Status.UPDATED;case UNCHANGED_PLAN->Status.UNCHANGED;default->throw new IllegalStateException();},c.targetId()==0?101L:c.targetId(),applied.nextVersion());}
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {
        @Bean Fixture scheduleAuthFixture(){return new Fixture();}
        @Bean @Primary MutableClock scheduleWebClock(){return new MutableClock();}
        @Bean Fake scheduleRepository(Clock clock){return new Fake(clock);}
        @Bean UserRepository navigationUserRepository(Fake f){return new UserRepository(){
            public jp.jobridge.attendance.dto.UserManagementResult.Listing search(StaffPrincipal a,SearchCriteria c,Instant n){throw new UnsupportedOperationException();}
            public jp.jobridge.attendance.dto.UserManagementResult.Detail detail(StaffPrincipal a,long id,Instant n){return new jp.jobridge.attendance.dto.UserManagementResult.Detail(jp.jobridge.attendance.dto.UserManagementResult.Status.SUCCESS,f.snapshot.user(),List.of(f.snapshot.latest()));}
            public UserRepository.Preview preview(StaffPrincipal a,UserRegistrationTokenStore.Binding b,Instant n){throw new UnsupportedOperationException();}
            public UserRepository.WriteResult change(StaffPrincipal a,UserRegistrationTokenStore.Binding b,Instant n,String address){throw new UnsupportedOperationException();}
        };}
    }
    @Test void weeklyOverviewListsSevenDaysMondayToSunday()throws Exception{var r=mvc.perform(getView(session(),"/schedules/daily",today())).andExpect(status().isOk()).andReturn();var b=html(r);
        assertTrue(b.contains("週間予定（表示のみ）"));assertTrue(b.contains("前の週"));assertTrue(b.contains("次の週"));
        for(String y:new String[]{"月","火","水","木","金","土","日"})assertTrue(b.contains("<td>"+y+"</td>"),y);
        assertTrue(b.contains("href=\"/schedules/daily?"));}
}
