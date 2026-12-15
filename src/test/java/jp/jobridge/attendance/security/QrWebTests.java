package jp.jobridge.attendance.security;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.QrPunchRepository.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 実Thymeleafの独立描画と既存MVC拒否。製品ControllerやDBを追加しない。 */
@SpringBootTest @AutoConfigureMockMvc @Import(AttendanceUnavailableWebTests.Fixtures.class)
class QrWebTests {
    @Autowired MockMvc mvc; @Autowired Fixture staff; @Autowired SessionService sessions;
    private final QrWebPresentation presentation=new QrWebPresentation();
    private static final String[] GETS={"/punch","/admin/terminals","/qr/punch.html","/templates/qr/punch.html"};
    private static final String[] POSTS={"/punch/request-id","/punch","/punch/result","/punch/ack","/users/1/qr/issue","/users/1/qr/reissue","/users/1/qr/revoke","/admin/terminals","/admin/terminals/register"};
    private String render(String name,Map<String,Object> values){var resolver=new ClassLoaderTemplateResolver();resolver.setPrefix("templates/");resolver.setSuffix(".html");resolver.setTemplateMode("HTML");resolver.setCharacterEncoding("UTF-8");resolver.setCacheable(false);var engine=new SpringTemplateEngine();engine.setTemplateResolver(resolver);var context=new Context(java.util.Locale.JAPAN);context.setVariables(values);return engine.process("qr/"+name,context);}
    private static void noActions(String html){assertFalse(html.contains("<form"));assertFalse(html.contains("<script"));assertFalse(html.contains("<input"));assertFalse(html.contains("<iframe"));assertFalse(html.contains("<img"));assertFalse(html.contains(" onclick="));assertFalse(html.contains("http-equiv="));assertFalse(html.contains("<a "));assertTrue(html.contains("disabled"));}
    private QrWebPresentation.PunchView success(String name){return presentation.fromWrite(new WriteResult(Outcome.COMMITTED,new QrPunchResult(QrPunchResult.Code.SUCCESS,QrPunchResult.Type.CHECK_IN,1L,2L,Instant.parse("2026-12-15T15:00:00Z").getEpochSecond(),name)));}
    private MockHttpSession session(StaffRole role){staff.active=true;staff.forced=false;staff.role=role;staff.authVersion=1;staff.readFailure=false;var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    @Test void punchDefaultStopped(){String html=render("punch",Map.of());assertTrue(html.contains("受付停止中"));noActions(html);}
    @Test void qrT77SuccessEscaped(){String html=render("punch",Map.of("punch",success("<script>alert(1)</script>")));assertTrue(html.contains("&lt;script&gt;"));assertTrue(html.contains("通所開始"));assertTrue(html.contains("2026/12/16 00:00:00"));noActions(html);}
    @Test void qrT34Rejected(){var r=QrPunchResult.reject(QrPunchResult.Code.INVALID_QR,null);String html=render("punch",Map.of("punch",presentation.fromWrite(new WriteResult(Outcome.COMMITTED,r))));assertTrue(html.contains("打刻受付不可"));assertFalse(html.contains("通所開始"));noActions(html);}
    @Test void qrT74UnknownStopped(){String html=render("punch",Map.of("punch",presentation.fromLookup(new LookupResult(LookupState.NOT_FOUND,null))));assertTrue(html.contains("結果未確認"));assertTrue(html.contains("再打刻せず"));noActions(html);}
    @Test void credentialUnknown(){String html=render("user-credential",Map.of());assertTrue(html.contains("未確認"));noActions(html);}
    @Test void credentialKnown(){String html=render("user-credential",Map.of("credentialStatus",presentation.credential(QrWebPresentation.CredentialState.ACTIVE)));assertTrue(html.contains("有効資格あり"));noActions(html);}
    @Test void credentialEscaped(){String html=render("user-credential",Map.of("credentialStatus","<script>alert(1)</script>"));assertTrue(html.contains("&lt;script&gt;"));noActions(html);}
    @Test void terminalsUnknown(){String html=render("terminals",Map.of());assertTrue(html.contains("未確認"));noActions(html);}
    @Test void qrT78TerminalNameEscapedAndNoHash(){var row=new Terminal(1,"<script>x</script>","a".repeat(64),true,0,TerminalAuthenticationService.LIFETIME_MS,1,null,null,1);String html=render("terminals",Map.of("terminals",List.of(presentation.terminal(row,0L))));assertTrue(html.contains("&lt;script&gt;"));assertTrue(html.contains("資格期限内"));assertFalse(html.contains(row.tokenHash()));noActions(html);}
    @Test void qrT22AnonymousGetsDenied()throws Exception{for(String path:GETS)mvc.perform(get(path)).andExpect(status().isUnauthorized());}
    @Test void qrT22AdminGetsDenied()throws Exception{var s=session(StaffRole.ADMIN);for(String path:GETS)mvc.perform(get(path).session(s)).andExpect(status().isForbidden());}
    @Test void qrT14StaffGetsDenied()throws Exception{var s=session(StaffRole.STAFF);for(String path:GETS)mvc.perform(get(path).session(s)).andExpect(status().isForbidden());}
    @Test void qrT24AdminPostsDeniedEvenWithCsrf()throws Exception{var s=session(StaffRole.ADMIN);for(String path:POSTS)mvc.perform(post(path).session(s).with(csrf())).andExpect(status().isForbidden());}
    @Test void qrT23TerminalGetsDenied()throws Exception{var term=UsernamePasswordAuthenticationToken.authenticated("synthetic-terminal",null,List.of(new SimpleGrantedAuthority("ROLE_TERMINAL")));for(String path:GETS)mvc.perform(get(path).with(authentication(term))).andExpect(status().isForbidden());}
}
