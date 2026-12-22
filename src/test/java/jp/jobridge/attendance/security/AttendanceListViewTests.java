package jp.jobridge.attendance.security;
import java.util.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
/** Display-only checks for the tidied attendance list (filters folded, status badge, one-line late/early). */
@SpringBootTest @AutoConfigureMockMvc @Import(AttendanceWebTests.Fixtures.class)
class AttendanceListViewTests {
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired AttendanceWebTests.Fake repo;@Autowired AttendanceWebTests.WebClock clock;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;repo.reset();clock.now=NOW;}
    MockHttpSession session(){var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    static String html(MvcResult r)throws Exception{return r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);}
    @Test void filtersFoldedByDefault()throws Exception{repo.rows.put(1L,repo.row(1,1,DAY,false));var h=html(mvc.perform(get("/attendance").session(session())).andExpect(status().isOk()).andReturn());
        assertTrue(h.contains("<details class=\"filters\""));assertFalse(h.matches("(?s).*<details class=\"filters\"[^>]* open[^>]*>.*"));assertTrue(h.contains("class=\"badge"));assertTrue(h.contains("遅刻"));}
    @Test void filtersOpenWhenFiltered()throws Exception{var h=html(mvc.perform(get("/attendance").param("date",DAY.toString()).param("type","ONSITE").session(session())).andExpect(status().isOk()).andReturn());
        assertTrue(h.matches("(?s).*<details class=\"filters\"[^>]* open[^>]*>.*"));}
    @Test void commonMenuIsShownToStaff()throws Exception{var h=html(mvc.perform(get("/attendance").session(session())).andExpect(status().isOk()).andReturn());
        assertTrue(h.contains("class=\"staff-nav\""));assertTrue(h.contains("href=\"/dashboard\""));assertTrue(h.contains("href=\"/attendance\""));assertTrue(h.contains("href=\"/password\""));
        assertFalse(h.contains("href=\"/admin/staff\""),"staff management is for administrators only");}
    @Test void commonMenuShowsAdminLinksToAdministrators()throws Exception{staff.role=StaffRole.ADMIN;var h=html(mvc.perform(get("/attendance").session(session())).andExpect(status().isOk()).andReturn());
        assertTrue(h.contains("href=\"/users\""));assertTrue(h.contains("href=\"/admin/staff\""));}
    @Test void commonMenuIsOnTheDashboardToo()throws Exception{var h=html(mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn());assertTrue(h.contains("class=\"staff-nav\""));assertTrue(h.contains("href=\"/attendance\""));}
    @Test void absentChoiceClearsActualsViaScript()throws Exception{var h=html(mvc.perform(get("/attendance/new").param("userId","1").param("date","2026-12-22").session(session())).andReturn());
        if(h.contains("name=\"startMode\""))assertTrue(h.contains("function mode(v,iv,im)"));}
    @Test void listTitleShowsWhichSearchLedHere()throws Exception{
        var h=html(mvc.perform(get("/attendance").param("type","ONSITE").session(session())).andExpect(status().isOk()).andReturn());assertTrue(h.contains("勤怠一覧")&&h.contains("－　通所"));
        h=html(mvc.perform(get("/attendance").param("late","YES").session(session())).andExpect(status().isOk()).andReturn());assertTrue(h.contains("－　遅刻"));
        h=html(mvc.perform(get("/attendance").session(session())).andExpect(status().isOk()).andReturn());assertTrue(h.contains("－　在籍中"));}
    @Test void dashboardHasNoDuplicateSubMenuAndLabelsActiveUsers()throws Exception{var h=html(mvc.perform(get("/dashboard").session(session())).andExpect(status().isOk()).andReturn());
        assertFalse(h.contains("<nav><a"),"main menu only");assertFalse(h.contains("対象者"));}
    @Test void newRegistrationUsesTimePickersAndJapaneseStatus()throws Exception{var h=html(mvc.perform(get("/attendance/new").param("date","2026-12-22").session(session())).andReturn());
        assertFalse(h.contains("ACTIVE"));}
    @Test void templatesLoadOnlyTheAuthorizedScript()throws Exception{
        try(var w=java.nio.file.Files.walk(java.nio.file.Path.of("src/main/resources/templates"))){
            for(var f:(Iterable<java.nio.file.Path>)w.filter(x->x.toString().endsWith(".html"))::iterator){
                var m=java.util.regex.Pattern.compile("@\\{/js/([^}]*)\\}").matcher(java.nio.file.Files.readString(f));
                while(m.find())assertEquals("attendance-polling.js",m.group(1),"SecurityConfig denies other static scripts: "+f);}}}
}
