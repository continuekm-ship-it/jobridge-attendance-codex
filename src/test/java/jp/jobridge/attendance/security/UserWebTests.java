package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jp.jobridge.attendance.dto.UserManagementResult.*;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.repository.UserRepository.*;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.HASH;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Existing full filter chain + real UserService and token store + fake repositories. No database. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(UserWebTests.Fixtures.class)
class UserWebTests {
    @Autowired MockMvc mvc;
    @Autowired Fixture data;
    @Autowired MutableClock clock;
    @Autowired SessionService sessions;
    @Autowired UserRepository repo;
    private static final LocalDate START=LocalDate.of(2026,12,1);
    private static final User U=new User(101,"架空利用者","カクウ",START,null,UserStatus.ACTIVE,4,0,0);
    private static final UserStatusHistory H=new UserStatusHistory(11,101,START,UserStatus.ACTIVE,START,null,1,0);
    @BeforeEach void setup() {
        reset(repo); data.active=true;data.forced=false;data.role=StaffRole.STAFF;data.authVersion=1;data.readFailure=false;
        data.attempts=new jp.jobridge.attendance.model.LoginAttemptState(0,null);data.hash=HASH;data.transactionFailure=null;
        when(repo.search(any(),any(),any())).thenReturn(new Listing(Status.SUCCESS,List.of(U),1,1));
        when(repo.detail(any(),eq(101L),any())).thenReturn(new Detail(Status.SUCCESS,U,List.of(H)));
        when(repo.preview(any(),any(),any())).thenAnswer(inv -> {
            var b=inv.getArgument(1,jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding.class);
            return b.targetId()==0?new Preview(Status.READY,null,null,0,null,false):new Preview(Status.READY,U,H,0,null,false);
        });
        when(repo.change(any(),any(),any(),nullable(String.class))).thenAnswer(inv -> {
            var b=inv.getArgument(1,jp.jobridge.attendance.security.UserRegistrationTokenStore.Binding.class);
            return new WriteResult(b.targetId()==0?Status.CREATED:Status.UPDATED,101L);
        });
    }
    private LocalDate today(){return LocalDate.ofInstant(clock.instant(),ZoneId.of("Asia/Tokyo"));}
    // Server-created authenticated session; still passes the actual validation and authorization filters.
    private MockHttpSession session() {
        var principal=data.principal(); var s=new MockHttpSession();
        s.setAttribute(SessionService.ATTRIBUTE,sessions.open(principal));
        var ctx=SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new SimpleGrantedAuthority(principal.role().authorityName()))));
        s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx); return s;
    }
    private String token(MockHttpSession s,String path)throws Exception {
        var r=mvc.perform(get(path).session(s)).andExpect(status().isOk()).andExpect(view().name("users/form")).andReturn();
        return (String)r.getModelAndView().getModel().get("token");
    }
    private MockHttpServletRequestBuilder create(MockHttpSession s,String t,String name,String step) {
        return createWithState(s,t,name,step,"ACTIVE");
    }
    private MockHttpServletRequestBuilder createWithState(MockHttpSession s,String t,String name,String step,String state) {
        return post("/users").session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED).with(csrf())
                .param("token",t).param("step",step).param("name",name).param("kana","").param("start",START.toString()).param("end","").param("state",state);
    }
    private MockHttpServletRequestBuilder update(MockHttpSession s,String t,String id,String version,String state,String effective,String step) {
        return post("/users/"+id).session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED).with(csrf())
                .param("token",t).param("step",step).param("name",U.name()).param("kana",U.nameKana()).param("start",START.toString()).param("end","")
                .param("state",state).param("version",version).param("effective",effective);
    }
    private static String body(MvcResult r)throws Exception{return r.getResponse().getContentAsString(StandardCharsets.UTF_8);}

    @Test void usrT01T19T79StaffListDefaultsActive() throws Exception {
        mvc.perform(get("/users").session(session())).andExpect(status().isOk()).andExpect(view().name("users/list"))
                .andExpect(model().attribute("stateFilter","ACTIVE")).andExpect(model().attribute("page",1L)).andExpect(header().string("Cache-Control","no-store"));
        verify(repo).search(any(),eq(new SearchCriteria(null,UserStatus.ACTIVE,1)),any());
    }
    @Test void usrT20AdminAndRealLoginAllowed() throws Exception {
        data.role=StaffRole.ADMIN;
        var s=(MockHttpSession)mvc.perform(post("/login").with(csrf()).param("loginId","fictional").param("password",OLD))
                .andExpect(status().isSeeOther()).andReturn().getRequest().getSession(false);
        mvc.perform(get("/users").session(s)).andExpect(status().isOk());
    }
    @Test void usrT02T79SearchUsesAllAndLiteralPattern() throws Exception {
        mvc.perform(get("/users").session(session()).param("state","ALL").param("q","　!%_　"))
                .andExpect(status().isOk()).andExpect(model().attribute("stateFilter","ALL"));
        verify(repo).search(any(),eq(new SearchCriteria("%!!!%!_%",null,1)),any());
    }
    @Test void usrT03EmptyList() throws Exception {
        when(repo.search(any(),any(),any())).thenReturn(new Listing(Status.SUCCESS,List.of(),0,1));
        var r=mvc.perform(get("/users").session(session())).andExpect(status().isOk()).andReturn();
        assertTrue(body(r).contains("該当する利用者がいません。"));
    }
    @Test void usrT34T81PageBoundaryAndRangeCorrection() throws Exception {
        var rows=java.util.stream.LongStream.rangeClosed(101,120).mapToObj(i->new User(i,"架空利用者"+i,"カクウ",START,null,UserStatus.ACTIVE,4,0,0)).toList();
        when(repo.search(any(),eq(new SearchCriteria(null,UserStatus.ACTIVE,1)),any())).thenReturn(new Listing(Status.SUCCESS,rows,21,1));
        when(repo.search(any(),eq(new SearchCriteria(null,UserStatus.ACTIVE,99)),any())).thenReturn(new Listing(Status.SUCCESS,List.of(new User(121,"架空利用者121","カクウ",START,null,UserStatus.ACTIVE,4,0,0)),21,2));
        var s=session(); mvc.perform(get("/users").session(s)).andExpect(status().isOk()).andExpect(model().attribute("users",rows)).andExpect(model().attribute("next",2L));
        mvc.perform(get("/users").session(s).param("page","99")).andExpect(status().isOk()).andExpect(model().attribute("page",2L)).andExpect(model().attribute("previous",1L))
                .andExpect(model().attribute("users",List.of(new User(121,"架空利用者121","カクウ",START,null,UserStatus.ACTIVE,4,0,0))));
    }
    @Test void usrT61T80BadPageAndSearchRejected() throws Exception {
        var s=session(); for(String page:List.of("0","-1","abc","999999999999999999999999","9223372036854775807"))
            mvc.perform(get("/users").session(s).param("page",page)).andExpect(status().isBadRequest());
        mvc.perform(get("/users").session(s).param("q","x".repeat(101))).andExpect(status().isBadRequest());
        verifyNoInteractions(repo);
        mvc.perform(get("/users").session(s).param("q","x".repeat(100))).andExpect(status().isOk());
    }
    @Test void usrT16DetailAndNotFound() throws Exception {
        var s=session();mvc.perform(get("/users/101").session(s)).andExpect(status().isOk()).andExpect(view().name("users/detail"));
        when(repo.detail(any(),eq(102L),any())).thenReturn(Detail.failure(Status.NOT_FOUND));
        mvc.perform(get("/users/102").session(s)).andExpect(status().isNotFound());
    }
    @Test void usrT25EscapedListDetailAndEdit() throws Exception {
        var malicious=new User(101,"<script>test</script>","\" onfocus=\"test",START,null,UserStatus.ACTIVE,4,0,0);
        when(repo.search(any(),any(),any())).thenReturn(new Listing(Status.SUCCESS,List.of(malicious),1,1));
        when(repo.detail(any(),eq(101L),any())).thenReturn(new Detail(Status.SUCCESS,malicious,List.of(H)));
        var s=session(); for(String path:List.of("/users","/users/101","/users/101/edit")){
            String html=body(mvc.perform(get(path).session(s)).andExpect(status().isOk()).andReturn());
            assertFalse(html.contains("<script>test</script>"));assertFalse(java.util.regex.Pattern.compile("<input[^>]*\"\\s+onfocus\\s*=\\s*\"",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(html).find());assertTrue(html.contains("&lt;script&gt;test&lt;/script&gt;"));
        }
    }
    @Test void usrT85InitialValuesAndCsrf() throws Exception {
        var r=mvc.perform(get("/users/new").session(session())).andExpect(status().isOk()).andReturn();
        String html=body(r);assertTrue(html.contains("name=\"_csrf\""));assertTrue(html.contains(today().toString()));
        var v=(jp.jobridge.attendance.service.UserChangePolicy.Input)r.getModelAndView().getModel().get("value");
        assertEquals(UserStatus.ACTIVE,v.status());assertEquals(today(),v.start());assertNull(v.end());
    }
    @Test void usrT06T31EmptyOrBlankNameRejected() throws Exception {
        var s=session();String t=token(s,"/users/new");
        for(String n:List.of("","　 ")) mvc.perform(create(s,t,n,"INSPECT")).andExpect(status().isBadRequest());
        verifyNoInteractions(repo);
    }
    @Test void usrT12T63InvalidStateAndExtraDuplicateFieldsRejected() throws Exception {
        var s=session();String t=token(s,"/users/new");
        mvc.perform(createWithState(s,t,"架空","INSPECT","OTHER")).andExpect(status().isBadRequest());
        mvc.perform(create(s,t,"架空","SUBMIT").param("actorId","999")).andExpect(status().isBadRequest());
        mvc.perform(create(s,t,"架空","SUBMIT").param("name","別名")).andExpect(status().isBadRequest());
        verifyNoInteractions(repo);
    }
    @Test void usrT23MissingOrInvalidCsrfRejected() throws Exception {
        var s=session();String t=token(s,"/users/new");
        mvc.perform(post("/users").session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token",t).param("step","SUBMIT"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/users").session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED).with(csrf().useInvalidToken()).param("token",t))
                .andExpect(status().isForbidden()); verifyNoInteractions(repo);
    }
    @Test void usrT35ConfirmationBeforeWriteAndPrg() throws Exception {
        doReturn(new Preview(Status.READY,null,null,0,null,true)).when(repo).preview(any(),any(),any());
        var s=session();String t=token(s,"/users/new");
        mvc.perform(create(s,t,"架空","INSPECT")).andExpect(status().isOk()).andExpect(model().attribute("stage","CONFIRM"));
        mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isOk()).andExpect(model().attribute("stage","CONFIRM"));
        verify(repo,never()).change(any(),any(),any(),nullable(String.class));
        mvc.perform(create(s,t,"架空","CONFIRM")).andExpect(status().isOk()).andExpect(model().attribute("stage","SUBMIT"));
        verify(repo,never()).change(any(),any(),any(),nullable(String.class));
        mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isSeeOther()).andExpect(header().string("Location","/users/101"));
        verify(repo,times(1)).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT43ReplayDoesNotWriteAgain() throws Exception {
        var s=session();String t=token(s,"/users/new");
        mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isSeeOther());
        doReturn(new Preview(Status.READY,null,null,0,null,true)).when(repo).preview(any(),any(),any());
        mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isSeeOther()).andExpect(header().string("Location","/users/101"));
        verify(repo,times(1)).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT44ConcurrentSameTokenOnlyOneWrite() throws Exception {
        var s=session();String t=token(s,"/users/new");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        doAnswer(inv->{entered.countDown();if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("TEST_TIMEOUT");return new WriteResult(Status.CREATED,101L);}).when(repo).change(any(),any(),any(),nullable(String.class));
        try(var executor=Executors.newSingleThreadExecutor()) {
            var first=executor.submit(()->mvc.perform(create(s,t,"架空","SUBMIT")).andReturn().getResponse().getStatus());
            try {assertTrue(entered.await(5,TimeUnit.SECONDS));mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isConflict());}
            finally {release.countDown();}
            assertEquals(303,first.get(5,TimeUnit.SECONDS).intValue());
        }
        verify(repo,times(1)).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT45T64TamperingAfterConfirmationRejected() throws Exception {
        doReturn(new Preview(Status.READY,null,null,0,null,true)).when(repo).preview(any(),any(),any());
        var s=session();String t=token(s,"/users/new");
        mvc.perform(create(s,t,"架空","INSPECT")).andExpect(status().isOk());
        mvc.perform(create(s,t,"架空","CONFIRM")).andExpect(status().isOk());
        mvc.perform(create(s,t,"改変","SUBMIT")).andExpect(status().isBadRequest());
        verify(repo,never()).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT46OtherSessionAndExpiredTokenRejected() throws Exception {
        var s=session();String t=token(s,"/users/new");
        mvc.perform(create(session(),t,"架空","SUBMIT")).andExpect(status().isBadRequest());
        clock.advance(300);mvc.perform(get("/users").session(s)).andExpect(status().isOk());
        clock.advance(300);mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isBadRequest());
        verify(repo,never()).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT39PastFutureStatusEffectiveRejected() throws Exception {
        var s=session();String t=token(s,"/users/101/edit");
        for(LocalDate d:List.of(today().minusDays(1),today().plusDays(1)))
            mvc.perform(update(s,t,"101","4","SUSPENDED",d.toString(),"INSPECT")).andExpect(status().isBadRequest());
        verify(repo,never()).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT89OtherTargetCannotReuseConfirmedToken() throws Exception {
        var s=session();String t=token(s,"/users/101/edit");String date=today().toString();
        mvc.perform(update(s,t,"101","4","SUSPENDED",date,"INSPECT")).andExpect(status().isOk()).andExpect(model().attribute("stage","CONFIRM"));
        mvc.perform(update(s,t,"101","4","SUSPENDED",date,"CONFIRM")).andExpect(status().isOk());
        mvc.perform(update(s,t,"102","4","SUSPENDED",date,"SUBMIT")).andExpect(status().isBadRequest());
        mvc.perform(update(s,t,"101","4","SUSPENDED",date,"SUBMIT")).andExpect(status().isSeeOther());
        verify(repo,times(1)).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT21T22T75AnonymousTerminalAndForcedDenied() throws Exception {
        mvc.perform(get("/users")).andExpect(status().isUnauthorized());
        mvc.perform(post("/users").with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED)).andExpect(status().isUnauthorized());
        var terminal=org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated("synthetic-terminal",null,List.of(new SimpleGrantedAuthority("ROLE_TERMINAL")));
        mvc.perform(get("/users").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(terminal))).andExpect(status().isForbidden());
        data.forced=true;var s=session();mvc.perform(get("/users").session(s)).andExpect(status().isForbidden());verifyNoInteractions(repo);
    }
    @Test void usrT22ExpiredOrChangedAuthDenied() throws Exception {
        var s=session();data.authVersion++;mvc.perform(get("/users").session(s)).andExpect(status().isUnauthorized());
        var expired=session();clock.advance(600);mvc.perform(get("/users").session(expired)).andExpect(status().isUnauthorized());verifyNoInteractions(repo);
    }
    @Test void usrT30T76UnapprovedRoutesMethodsAndQueryWriteDenied() throws Exception {
        var s=session();String t=token(s,"/users/new");
        mvc.perform(delete("/users/101").session(s).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/users/101/delete").session(s)).andExpect(status().isForbidden());
        mvc.perform(post("/users/new").session(s).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/users?actorId=1").session(s).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("token",t)).andExpect(status().isBadRequest());
        verifyNoInteractions(repo);
    }
    @Test void usrT77T92UnknownDoesNotExposeOrRetryAndClosesHttpSession() throws Exception {
        var s=session();String t=token(s,"/users/new");
        doThrow(new IllegalStateException("synthetic-secret-sql")).when(repo).change(any(),any(),any(),nullable(String.class));
        var r=mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Location")).andReturn();
        String html=body(r);assertFalse(html.contains(t));assertFalse(html.contains("synthetic-secret-sql"));assertTrue(html.contains("自動再実行は行いません"));assertTrue(s.isInvalid());
        verify(repo,times(1)).change(any(),any(),any(),nullable(String.class));
    }
    @Test void usrT78T96SessionLostDuringWriteDoesNotShowSuccess() throws Exception {
        var s=session();String t=token(s,"/users/new");
        doAnswer(inv->{data.authVersion++;return new WriteResult(Status.CREATED,101L);}).when(repo).change(any(),any(),any(),nullable(String.class));
        mvc.perform(create(s,t,"架空","SUBMIT")).andExpect(status().isServiceUnavailable()).andExpect(header().doesNotExist("Location"));
        assertTrue(s.isInvalid());verify(repo,times(1)).change(any(),any(),any(),nullable(String.class));
    }
    @Test void supplementalExplicitActivityExtendsIdleButNotPassiveStatus() throws Exception {
        var s=session();clock.advance(540);mvc.perform(get("/users").session(s)).andExpect(status().isOk());
        clock.advance(60);mvc.perform(get("/session/status").session(s)).andExpect(status().isOk());
        clock.advance(540);mvc.perform(get("/session/status").session(s)).andExpect(status().isUnauthorized());
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class Fixtures {
        @Bean Fixture userAuthFixture(){return new Fixture();}
        @Bean @Primary MutableClock userWebClock(){return new MutableClock();}
        @Bean UserRepository userRepository(){return mock(UserRepository.class);}
    }
}
