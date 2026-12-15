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
class AttendancePollingWebTests {
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired AttendanceWebTests.Fake repo;@Autowired AttendanceWebTests.WebClock clock;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;repo.reset();clock.now=NOW;}
    MockHttpSession session(){var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    static String html(MvcResult r)throws Exception{return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);}
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder poll(MockHttpSession s){return get("/attendance/data").session(s).param("date",DAY.toString());}
    @Test void t41DataAndNoStore()throws Exception{mvc.perform(poll(session())).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store")).andExpect(jsonPath("$.date").value(DAY.toString())).andExpect(jsonPath("$.total").value("2")).andExpect(jsonPath("$.rows[0].state").value("未確認"));}
    @Test void t21DateRange()throws Exception{var d=DAY.minusDays(1);repo.rows.put(1L,repo.row(1,1,d,false));mvc.perform(get("/attendance").session(session()).param("startDate",d.toString()).param("endDate",DAY.toString())).andExpect(status().isOk()).andExpect(model().attribute("total",1L)).andExpect(model().attribute("pollToday",false));}
    @Test void t22Max31()throws Exception{mvc.perform(get("/attendance").session(session()).param("startDate",DAY.minusDays(30).toString()).param("endDate",DAY.toString())).andExpect(status().isOk());}
    @Test void t22Reject32()throws Exception{mvc.perform(get("/attendance").session(session()).param("startDate",DAY.minusDays(31).toString()).param("endDate",DAY.toString())).andExpect(status().isBadRequest());assertEquals(0,repo.queryCalls);}
    @Test void t23InvalidDate()throws Exception{mvc.perform(get("/attendance").session(session()).param("date","2026-02-30")).andExpect(status().isBadRequest());}
    @Test void t23Reverse()throws Exception{mvc.perform(get("/attendance").session(session()).param("startDate",DAY.toString()).param("endDate",DAY.minusDays(1).toString())).andExpect(status().isBadRequest());}
    @Test void t23Future()throws Exception{mvc.perform(get("/attendance").session(session()).param("date",DAY.plusDays(1).toString())).andExpect(status().isBadRequest());}
    @Test void t26LongName()throws Exception{mvc.perform(get("/attendance").session(session()).param("name","あ".repeat(101))).andExpect(status().isBadRequest());}
    @Test void t27StateFilter()throws Exception{mvc.perform(poll(session()).param("state","UNCONFIRMED")).andExpect(status().isOk()).andExpect(jsonPath("$.total").value("2"));}
    @Test void t35FormNoPage()throws Exception{var r=mvc.perform(get("/attendance").session(session())).andExpect(status().isOk()).andReturn();assertFalse(html(r).contains("name=\"page\""));assertTrue(html(r).contains("検索（1ページ目）"));}
    @Test void t37Clamped()throws Exception{mvc.perform(poll(session()).param("page","99")).andExpect(status().isOk()).andExpect(jsonPath("$.page").value("1"));}
    @Test void t37Empty()throws Exception{mvc.perform(poll(session()).param("name","not-found")).andExpect(status().isOk()).andExpect(jsonPath("$.total").value("0")).andExpect(jsonPath("$.rows").isEmpty());}
    @Test void t44PastPollingRefused()throws Exception{mvc.perform(get("/attendance/data").session(session()).param("date",DAY.minusDays(1).toString())).andExpect(status().isConflict());assertEquals(0,repo.queryCalls);}
    @Test void t44RangePollingRefused()throws Exception{mvc.perform(get("/attendance/data").session(session()).param("startDate",DAY.minusDays(1).toString()).param("endDate",DAY.toString())).andExpect(status().isBadRequest());}
    @Test void t44MidnightBeforeRead()throws Exception{clock.now=NOW.plusSeconds(9*3600);var fresh=session();mvc.perform(poll(fresh)).andExpect(status().isConflict());assertEquals(0,repo.queryCalls);}
    @Test void t44MidnightDuringRead()throws Exception{clock.now=DAY.atTime(23,59,59).atZone(JST).toInstant();var s=session();repo.afterQuery=()->clock.now=clock.now.plusSeconds(1);mvc.perform(poll(s)).andExpect(status().isConflict());}
    @Test void t47Failure()throws Exception{repo.queryFailure=true;mvc.perform(poll(session())).andExpect(status().isServiceUnavailable()).andExpect(content().string(""));}
    @Test void t47Recovery()throws Exception{var s=session();repo.queryFailure=true;mvc.perform(poll(s)).andExpect(status().isServiceUnavailable());repo.queryFailure=false;mvc.perform(poll(s)).andExpect(status().isOk()).andExpect(jsonPath("$.total").value("2"));}
    @Test void t48WarningNoExtend()throws Exception{var s=session();clock.now=NOW.plusSeconds(540);mvc.perform(poll(s)).andExpect(status().isOk()).andExpect(jsonPath("$.warning").value(true));clock.now=NOW.plusSeconds(600);mvc.perform(poll(s)).andExpect(status().isUnauthorized());}
    @Test void t49Absolute()throws Exception{var s=session();var h=(SessionService.Handle)s.getAttribute(SessionService.ATTRIBUTE);var a=staff.principal();for(int i=1;i<=86;i++){clock.now=NOW.plusSeconds(i*500L);assertNotNull(sessions.validate(h,a,true));}clock.now=NOW.plusSeconds(43200);mvc.perform(get("/dashboard/data").session(s).param("date",LocalDate.ofInstant(clock.now,JST).toString())).andExpect(status().isUnauthorized());}
    @Test void t50RevokedDuringRead()throws Exception{var s=session();repo.afterQuery=()->staff.authVersion++;mvc.perform(poll(s)).andExpect(status().isForbidden()).andExpect(content().string(""));assertTrue(s.isInvalid());}
    @Test void t52Anonymous()throws Exception{mvc.perform(get("/attendance/data").param("date",DAY.toString())).andExpect(status().isUnauthorized());}
    @Test void t52Terminal()throws Exception{mvc.perform(get("/attendance/data").param("date",DAY.toString()).with(user("terminal").roles("TERMINAL"))).andExpect(status().isForbidden());}
    @Test void t52Forced()throws Exception{staff.forced=true;mvc.perform(poll(session())).andExpect(status().isForbidden());assertEquals(0,repo.queryCalls);}
    @Test void t53DuplicateParam()throws Exception{mvc.perform(poll(session()).param("date",DAY.toString())).andExpect(status().isBadRequest());}
    @Test void t53UnknownParam()throws Exception{mvc.perform(poll(session()).param("staffId","1")).andExpect(status().isBadRequest());}
    @Test void t53InjectionLiteral()throws Exception{mvc.perform(poll(session()).param("name","%' OR 1=1 --")).andExpect(status().isOk()).andExpect(jsonPath("$.total").value("0"));}
    @Test void t54DeletedStateRejected()throws Exception{mvc.perform(poll(session()).param("state","DELETED")).andExpect(status().isBadRequest());}
    @Test void t54DeletedNotReturned()throws Exception{repo.rows.put(42L,repo.row(42,1,DAY,true));mvc.perform(poll(session())).andExpect(status().isOk()).andExpect(jsonPath("$.rows[0].state").value("未確認"));}
    @Test void t60ScriptAvailable()throws Exception{var r=mvc.perform(get("/js/attendance-polling.js").session(session())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("5000"));assertTrue(html(r).contains("textContent"));assertFalse(html(r).contains("innerHTML"));}
    @Test void scriptAnonymousDenied()throws Exception{mvc.perform(get("/js/attendance-polling.js")).andExpect(status().isUnauthorized());}
    @Test void dataPostDenied()throws Exception{mvc.perform(post("/attendance/data").session(session()).with(csrf())).andExpect(status().isForbidden());}
}
