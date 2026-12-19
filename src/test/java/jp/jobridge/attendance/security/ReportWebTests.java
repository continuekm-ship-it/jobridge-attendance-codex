package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.ReportPageView;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.ReportRepository;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static jp.jobridge.attendance.security.AttendanceWebTests.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real Spring MVC/security/Thymeleaf with existing in-memory staff, attendance and Clock fixtures. */
@SpringBootTest @AutoConfigureMockMvc @Import({AttendanceWebTests.Fixtures.class,ReportWebTests.Fixtures.class})
class ReportWebTests {
    @Autowired MockMvc mvc; @Autowired Fixture staff; @Autowired SessionService sessions;
    @Autowired AttendanceWebTests.WebClock clock;
    @Autowired AttendanceWebTests.Fake attendance;
    @Autowired ReportFake repo;

    @BeforeEach void reset(){
        staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;
        clock.now=NOW;attendance.reset();repo.reset();
    }
    static MockHttpSession session(Fixture staff,SessionService sessions){
        var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));
        var ctx=SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));
        s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;
    }
    MockHttpSession session(){return session(staff,sessions);}
    static String html(MvcResult r)throws Exception{return r.getResponse().getContentAsString(StandardCharsets.UTF_8);}
    static ReportPageView data(MvcResult r){return (ReportPageView)r.getModelAndView().getModel().get("data");}
    static void noData(MvcResult r){assertNull(r.getModelAndView().getModel().get("data"));}
    private MockHttpServletRequestBuilder period(String path,LocalDate from,LocalDate to,MockHttpSession s){
        return get(path).session(s).param("startDate",from.toString()).param("endDate",to.toString());
    }
    private MockHttpServletRequestBuilder daily(LocalDate from,LocalDate to,long id,MockHttpSession s){
        return period("/reports/daily",from,to,s).param("userId",Long.toString(id));
    }

    @Test void monthlyDefaultsJstAndAll14Metrics()throws Exception{
        attendance.rows.put(1L,attendance.row(1,1,DAY,false));
        attendance.rows.put(2L,attendance.row(2,2,DAY,true));
        var r=mvc.perform(get("/reports/monthly").session(session())).andExpect(status().isOk()).andExpect(view().name("reports")).andReturn();
        var v=data(r);var month=YearMonth.from(DAY);
        assertEquals(month.atDay(1),repo.criteria.from());assertEquals(month.atEndOfMonth(),repo.criteria.to());
        assertEquals(List.of("1","0","0","1","0","1","0","60","300","0","300","0","0","0"),v.totals());
        assertEquals(14,v.headings().size());assertEquals(2,v.summaries().size());
        assertEquals("1",v.summaries().getFirst().values().getFirst());
        assertTrue(html(r).contains("施設合計"));assertTrue(html(r).contains("/reports/daily"));
        assertFalse(html(r).contains("旧備考"));assertEquals(1,repo.calls);assertEquals(0,attendance.queryCalls);
    }
    @Test void leapMonth()throws Exception{
        mvc.perform(get("/reports/monthly").param("month","2024-02").session(session())).andExpect(status().isOk());
        assertEquals(LocalDate.of(2024,2,1),repo.criteria.from());assertEquals(LocalDate.of(2024,2,29),repo.criteria.to());
    }
    @Test void max366And367Rejected()throws Exception{
        var s=session();mvc.perform(period("/reports/monthly",DAY.minusDays(365),DAY,s)).andExpect(status().isOk());
        assertEquals(1,repo.calls);
        mvc.perform(period("/reports/monthly",DAY.minusDays(366),DAY,s)).andExpect(status().isBadRequest());
        assertEquals(1,repo.calls);
    }
    @Test void invalidParametersNeverRead()throws Exception{
        var s=session();
        for(var r:List.of(get("/reports/monthly").param("month","2026-13"),get("/reports/monthly").param("month","2026-1"),
            get("/reports/monthly").param("month","2026-12","2026-12"),get("/reports/monthly").param("startDate",DAY.toString()),
            get("/reports/monthly").param("startDate","2026-02-30").param("endDate",DAY.toString()),
            get("/reports/monthly").param("month","2026-12").param("startDate",DAY.toString()).param("endDate",DAY.toString()),
            get("/reports/monthly").param("userId","1"),get("/reports/monthly").param("other","x"),
            get("/reports/monthly").param("startDate",DAY.toString()).param("endDate",DAY.minusDays(1).toString())))
            mvc.perform(r.session(s)).andExpect(status().isBadRequest());
        assertEquals(0,repo.calls);
    }
    @Test void individualRequiredAndStrictId()throws Exception{
        var s=session();mvc.perform(get("/reports/daily").session(s)).andExpect(status().isBadRequest());
        for(String id:List.of("0","-1","1 OR 1=1","9223372036854775808",""))
            mvc.perform(get("/reports/daily").param("userId",id).session(s)).andExpect(status().isBadRequest());
        mvc.perform(get("/reports/daily").param("userId","1","2").session(s)).andExpect(status().isBadRequest());
        assertEquals(0,repo.calls);
    }
    @Test void individualAllDatesAndSelectedTotal()throws Exception{
        attendance.rows.put(1L,attendance.row(1,1,DAY,false));
        attendance.rows.put(2L,attendance.row(2,2,DAY,false));
        var r=mvc.perform(daily(DAY.minusDays(1),DAY.plusDays(1),1,session())).andExpect(status().isOk()).andReturn();
        var v=data(r);assertEquals("1",v.userId());assertEquals(3,v.dailyRows().size());
        assertEquals(List.of("未確認","退所済み","未来日"),v.dailyRows().stream().map(ReportPageView.Daily::state).toList());
        assertEquals("1",v.totals().getFirst());assertTrue(html(r).contains("個人合計"));assertFalse(html(r).contains("架空利用者2"));
        assertFalse(html(r).contains("旧備考"));assertEquals(1,repo.calls);
    }
    @Test void savedPlanAndReferenceAreDistinct()throws Exception{
        attendance.rows.put(1L,attendance.row(1,1,DAY,false));
        attendance.base=List.of(new BaseSchedule(5,1,DAY.minusDays(1),LocalTime.of(10,0),LocalTime.of(14,0),1,1,0,0));
        var r=mvc.perform(daily(DAY.minusDays(1),DAY,1,session())).andExpect(status().isOk()).andReturn();
        var rows=data(r).dailyRows();assertTrue(rows.getFirst().plan().contains("10:00"));assertTrue(rows.getFirst().plan().contains("参考予定"));
        assertTrue(rows.getLast().plan().contains("09:00"));assertTrue(rows.getLast().plan().contains("保存済み"));
        assertTrue(html(r).contains("過去の予定を完全に復元するものではありません"));
    }
    @Test void historyUnknownAndActualRetained()throws Exception{
        attendance.noHistory=true;attendance.rows.put(1L,attendance.row(1,1,DAY.minusDays(1),false));
        var r=mvc.perform(daily(DAY.minusDays(2),DAY.minusDays(1),1,session())).andExpect(status().isOk()).andReturn();
        var v=data(r);assertEquals("履歴確認",v.dailyRows().getFirst().state());assertEquals("集計対象",v.dailyRows().getLast().target());
        assertTrue(v.dailyRows().getLast().review().contains("要確認"));assertEquals("1",v.totals().getFirst());assertEquals(2,v.reviews().size());
    }
    @Test void inactiveAndOutsidePeriodAreDistinguished()throws Exception{
        attendance.users.put(1L,new User(1,"架空",null,DAY.minusDays(40),DAY.minusDays(1),UserStatus.SUSPENDED,1,0,0));
        var r=mvc.perform(daily(DAY,DAY,1,session())).andExpect(status().isOk()).andReturn();
        var v=data(r);assertEquals("対象外",v.dailyRows().getFirst().target());
        assertTrue(v.dailyRows().getFirst().review().contains("非在籍"));assertTrue(v.dailyRows().getFirst().review().contains("在籍期間外"));
        assertTrue(v.summaries().isEmpty());assertEquals("0",v.totals().getFirst());
    }
    @Test void trueEmptyAndMissingUserDistinguished()throws Exception{
        attendance.users.clear();var s=session();
        var r=mvc.perform(get("/reports/monthly").session(s)).andExpect(status().isOk()).andReturn();
        assertTrue(data(r).summaries().isEmpty());assertTrue(data(r).totals().stream().allMatch("0"::equals));
        noData(mvc.perform(get("/reports/daily").session(s).param("userId","99")).andExpect(status().isBadRequest()).andReturn());
    }
    @Test void singleDayCountsReuse()throws Exception{
        attendance.rows.put(1L,attendance.row(1,1,DAY,false));
        var r=mvc.perform(period("/reports/monthly",DAY,DAY,session())).andExpect(status().isOk()).andReturn();
        assertEquals(List.of("2","1","0","0","1","0","0"),data(r).dayCounts().stream().map(ReportPageView.Count::value).toList());
    }
    @Test void deniedPrincipalsNoRead()throws Exception{
        for(String path:List.of("/reports/monthly","/reports/daily")){
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(user("terminal").roles("TERMINAL"))).andExpect(status().isForbidden());
        }
        staff.forced=true;mvc.perform(get("/reports/monthly").session(session())).andExpect(status().isForbidden());
        assertEquals(0,repo.calls);
    }
    @Test void adminAllowed()throws Exception{
        staff.role=StaffRole.ADMIN;mvc.perform(get("/reports/monthly").session(session())).andExpect(status().isOk());
        assertEquals(1,repo.calls);
    }
    @Test void failureNeverRenderedAsZero()throws Exception{
        repo.fail=true;var r=mvc.perform(get("/reports/monthly").session(session())).andExpect(status().isServiceUnavailable()).andReturn();
        noData(r);assertTrue(html(r).contains("情報取得失敗"));assertFalse(html(r).contains("施設合計"));
    }
    @Test void revokedDuringReadNoData()throws Exception{
        var s=session();repo.afterRead=()->staff.authVersion++;
        noData(mvc.perform(get("/reports/monthly").session(s)).andExpect(status().isForbidden()).andReturn());
        assertTrue(s.isInvalid());assertEquals(1,repo.calls);
    }
    @Test void expiryAndNonExtendingSessionChecks()throws Exception{
        var s=session();mvc.perform(get("/reports/monthly").session(s)).andExpect(status().isOk());
        clock.now=NOW.plusSeconds(540);mvc.perform(get("/session/status").session(s)).andExpect(status().isOk()).andExpect(jsonPath("$.warning").value(true));
        clock.now=NOW.plusSeconds(600);mvc.perform(get("/session/status").session(s)).andExpect(status().isUnauthorized());
        assertEquals(1,repo.calls);
    }
    @Test void htmlEscapingNoRawModelsOrAutoReportRefresh()throws Exception{
        attendance.users.put(1L,new User(1,"<script>架空</script>",null,DAY.minusDays(40),null,UserStatus.ACTIVE,1,0,0));
        var r=mvc.perform(get("/reports/monthly").session(session())).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(header().string("Referrer-Policy","no-referrer")).andReturn();
        String h=html(r);assertTrue(h.contains("&lt;script&gt;"));assertFalse(h.contains("<script>架空"));assertTrue(h.contains("data-enabled=\"false\""));
        assertTrue(h.contains("/js/attendance-polling.js"));assertTrue(h.contains("/session/status"));
        assertFalse(h.contains("name=\"passwordHash\""));assertFalse(h.contains("/reports/export"));
    }
    @Test void navigationAndPostDenied()throws Exception{
        var s=session();assertTrue(html(mvc.perform(get("/dashboard").session(s)).andExpect(status().isOk()).andReturn()).contains("/reports/monthly"));
        assertTrue(html(mvc.perform(get("/attendance").session(s)).andExpect(status().isOk()).andReturn()).contains("/reports/monthly"));
        for(String path:List.of("/reports/monthly","/reports/daily","/reports/export/facility","/reports/export/individual"))
            mvc.perform(post(path).session(s).with(csrf())).andExpect(status().isForbidden());
        assertEquals(0,repo.calls);assertEquals(0,attendance.writes);
    }

    static final class ReportFake implements ReportRepository {
        final AttendanceWebTests.Fake attendance; int calls; ReportCriteria criteria; boolean fail; Runnable afterRead;
        ReportFake(AttendanceWebTests.Fake attendance){this.attendance=attendance;reset();}
        void reset(){calls=0;criteria=null;fail=false;afterRead=()->{};}
        @Override public Read read(StaffPrincipal a,ReportCriteria q,LocalDate reference,Instant requested){
            calls++;criteria=q;if(fail)return new Read(Status.UNAVAILABLE,List.of());
            var users=attendance.users.values().stream().filter(u->q.userId()==null||q.userId()==u.id())
                .map(u->new UserEvidence(u,attendance.historyFor(u),
                    attendance.rows.values().stream().filter(r->r.userId()==u.id()&&q.contains(r.attendanceDate())).toList(),
                    attendance.base.stream().filter(b->b.userId()==u.id()).toList(),List.of())).toList();
            afterRead.run();return new Read(Status.READY,users);
        }
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {
        @Bean ReportFake reportFixture(AttendanceWebTests.Fake a){return new ReportFake(a);}
    }
}

/** Report-only context: script availability must not grant attendance routes. */
@SpringBootTest @AutoConfigureMockMvc @Import({DashboardUnavailableWebTests.Fixtures.class,ReportOnlyWebTests.Fixtures.class})
class ReportOnlyWebTests {
    @Autowired MockMvc mvc; @Autowired Fixture staff; @Autowired SessionService sessions;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;}
    @Test void independentReportAndSessionScript()throws Exception{
        var s=ReportWebTests.session(staff,sessions);
        mvc.perform(get("/reports/monthly").session(s)).andExpect(status().isOk());
        mvc.perform(get("/js/attendance-polling.js").session(s)).andExpect(status().isOk());
        mvc.perform(get("/dashboard").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/attendance").session(s)).andExpect(status().isForbidden());
    }
    @Test void scriptPermissionStillRequired()throws Exception{
        mvc.perform(get("/js/attendance-polling.js")).andExpect(status().isUnauthorized());
        mvc.perform(get("/js/attendance-polling.js").with(user("terminal").roles("TERMINAL"))).andExpect(status().isForbidden());
        staff.forced=true;mvc.perform(get("/js/attendance-polling.js").session(ReportWebTests.session(staff,sessions))).andExpect(status().isForbidden());
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {
        @Bean ReportRepository reportOnlyRepository(){return (a,q,d,n)->new ReportRepository.Read(Status.READY,List.of());}
    }
}

/** No report repository: the gate remains closed. */
@SpringBootTest @AutoConfigureMockMvc @Import(DashboardUnavailableWebTests.Fixtures.class)
class ReportUnavailableWebTests {
    @Autowired MockMvc mvc; @Autowired Fixture staff; @Autowired SessionService sessions; @Autowired ReportQueryService reports;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;}
    @Test void reportPathsClosedWithoutRepository()throws Exception{
        assertFalse(reports.available());var s=ReportWebTests.session(staff,sessions);
        mvc.perform(get("/reports/monthly").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/reports/daily").param("userId","1").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/js/attendance-polling.js").session(s)).andExpect(status().isForbidden());
    }
}
