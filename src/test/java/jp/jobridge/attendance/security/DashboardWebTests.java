package jp.jobridge.attendance.security;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.dto.PollingResponse;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.*;
import static jp.jobridge.attendance.security.AttendanceWebTests.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest @AutoConfigureMockMvc @Import(AttendanceWebTests.Fixtures.class)
class DashboardWebTests {
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired AttendanceWebTests.Fake repo;@Autowired AttendanceWebTests.WebClock clock;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;repo.reset();clock.now=NOW;}
    MockHttpSession session(){var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    static String html(MvcResult r)throws Exception{return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);}
    @Test void t01TodayJst()throws Exception{var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andExpect(view().name("dashboard/index")).andReturn();assertTrue(html(r).contains(DAY.toString()));}
    @Test void t02CountsAndLinks()throws Exception{repo.rows.put(1L,repo.row(1,1,DAY,false));var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn();var d=(PollingResponse)r.getModelAndView().getModel().get("data");assertEquals("2",d.cards().get(0).value());assertEquals("1",d.cards().get(1).value());assertEquals("1",d.cards().get(4).value());assertTrue(html(r).contains("type=ONSITE"));}
    @Test void t07Zero()throws Exception{repo.users.clear();var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn();assertTrue(((PollingResponse)r.getModelAndView().getModel().get("data")).cards().stream().allMatch(x->x.value().equals("0")));}
    @Test void t19PastOpenSeparate()throws Exception{var d=DAY.minusDays(40);var a=repo.row(3,1,d,false);repo.rows.put(3L,new Attendance(a.id(),a.userId(),d,a.attendanceType(),a.scheduledStartTime(),a.scheduledEndTime(),a.scheduleSource(),a.actualStartAtEpochS(),null,null,a.startMethod(),null,null,null,null,7L,false,null,null,1,0,0));var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn();var data=(PollingResponse)r.getModelAndView().getModel().get("data");assertEquals("2",data.cards().get(0).value());assertEquals("1",data.cards().getLast().value());mvc.perform(get("/attendance").param("mode","INCOMPLETE").session(session())).andExpect(status().isOk()).andExpect(model().attribute("total",1L));}
    @Test void t51Admin()throws Exception{staff.role=StaffRole.ADMIN;mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk());}
    @Test void t52Anonymous()throws Exception{mvc.perform(get("/dashboard")).andExpect(status().isUnauthorized());}
    @Test void t52Terminal()throws Exception{mvc.perform(get("/dashboard").with(user("terminal").roles("TERMINAL"))).andExpect(status().isForbidden());}
    @Test void t52Forced()throws Exception{staff.forced=true;mvc.perform(get("/dashboard").session(session())).andExpect(status().isForbidden());assertEquals(0,repo.queryCalls);}
    @Test void t47FailureNotZero()throws Exception{repo.queryFailure=true;var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isServiceUnavailable()).andReturn();assertNull(r.getModelAndView().getModel().get("data"));assertTrue(html(r).contains("情報取得失敗"));}
    @Test void invalidDashboardParameters()throws Exception{mvc.perform(get("/dashboard").param("other","1").session(session())).andExpect(status().isBadRequest());assertEquals(0,repo.queryCalls);}
    @Test void noStoreAndScriptLink()throws Exception{var r=mvc.perform(get("/dashboard").session(session())).andExpect(header().string("Cache-Control","no-store")).andExpect(header().string("Referrer-Policy","no-referrer")).andReturn();assertTrue(html(r).contains("/js/attendance-polling.js"));}
    @Test void noPostDashboard()throws Exception{mvc.perform(post("/dashboard").session(session()).with(csrf())).andExpect(status().isForbidden());}
    @Test void queryMissingDeniedContract()throws Exception{assertFalse(new AttendanceQueryService(null,sessions,clock).available());}
    @Test void t53NoRawModels()throws Exception{mvc.perform(get("/dashboard/data").param("date",DAY.toString()).session(session())).andExpect(status().isOk()).andExpect(jsonPath("$.cards[0].value").value("2")).andExpect(jsonPath("$.rows").isEmpty()).andExpect(jsonPath("$.passwordHash").doesNotExist());}
    @Test void rostersMatchCards()throws Exception{repo.rows.put(1L,repo.row(1,1,DAY,false));var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn();
        @SuppressWarnings("unchecked") var rosters=(java.util.List<jp.jobridge.attendance.dto.DashboardRosterView>)r.getModelAndView().getModel().get("rosters");
        assertEquals(3,rosters.size());assertTrue(rosters.stream().allMatch(x->x.ok()));
        assertEquals("1",rosters.get(0).total());assertEquals("0",rosters.get(1).total());assertEquals("1",rosters.get(2).total());
        assertEquals(1,rosters.get(0).items().size());assertFalse(rosters.get(0).more());
        var h=html(r);assertTrue(h.contains("名簿"));assertTrue(h.contains("出席（通所・在宅）"));assertTrue(h.contains("欠席"));assertTrue(h.contains("未確認（未連絡）"));assertTrue(h.contains("id=\"roster-stale\""));}
    @Test void rostersAreEmptyWhenNobody()throws Exception{repo.users.clear();var r=mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("該当する人は、いません。"));}
    @Test void rowDisplayHelpers(){var noPlan=new PollingResponse.Row("1","A","2026-12-21","通所","通所中","未設定 ～ 未設定","11:00 ～ 未登録","判定不能（予定なし）","判定不能（予定なし・実績未確定）","未確定","","詳細","/x");
        assertEquals("予定なし（判定なし）",noPlan.lateEarly());assertEquals("s-in",noPlan.badge());
        var plan=new PollingResponse.Row("1","A","2026-12-21","通所","退所済み","09:00 ～ 17:00","09:05 ～ 17:00","5分","なし","420分","","詳細","/x");
        assertEquals("遅刻：5分\n早退：なし",plan.lateEarly());assertEquals("s-done",plan.badge());}
    @Test void t60CardLabels()throws Exception{var r=mvc.perform(get("/dashboard").session(session())).andReturn();assertTrue(html(r).contains("過去日終了未登録"));assertTrue(html(r).contains("最終正常取得"));assertTrue(html(r).contains("aria-live"));}
}

/** Uses the existing auth-only context; no concrete query or attendance repository. */
@SpringBootTest @AutoConfigureMockMvc @Import(DashboardUnavailableWebTests.Fixtures.class)
class DashboardUnavailableWebTests {
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired AttendanceQueryService query;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;}
    private MockHttpSession session(){var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    @Test void dashboardClosed()throws Exception{assertFalse(query.available());mvc.perform(get("/dashboard").session(session())).andExpect(status().isForbidden());}
    @Test void dataClosed()throws Exception{for(String path:List.of("/dashboard/data","/attendance/data"))mvc.perform(get(path).session(session()).param("date",DAY.toString())).andExpect(status().isForbidden());}
    @Test void scriptClosed()throws Exception{mvc.perform(get("/js/attendance-polling.js").session(session())).andExpect(status().isForbidden());}
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false) static class Fixtures {
        @org.springframework.context.annotation.Bean Fixture reportAuthFixture(){return new Fixture();}
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary Clock reportAuthClock(){return Clock.fixed(NOW,JST);}
    }
}
