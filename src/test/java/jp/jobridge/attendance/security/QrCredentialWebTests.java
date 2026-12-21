package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import jp.jobridge.attendance.dto.UserManagementResult.*;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.model.UserStatusHistory;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import jp.jobridge.attendance.service.QrCredentialIssuer;
import jp.jobridge.attendance.service.SessionService;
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
import static jp.jobridge.attendance.service.AuthenticationServiceTests.HASH;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** QR issue / reissue in the browser: the existing filter chain + real UserService, fake repository and fake issuer. No database. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(QrCredentialWebTests.Fixtures.class)
class QrCredentialWebTests {
    @Autowired MockMvc mvc;
    @Autowired Fixture data;
    @Autowired SessionService sessions;
    @Autowired UserRepository repo;
    @Autowired QrCredentialIssuer issuer;
    private static final LocalDate START = LocalDate.of(2026, 12, 1);
    private static final User U = new User(101, "架空利用者", "カクウ", START, null, UserStatus.ACTIVE, 4, 0, 0);
    private static final UserStatusHistory H = new UserStatusHistory(11, 101, START, UserStatus.ACTIVE, START, null, 1, 0);
    private static final String TOKEN = "AbCdEfGhIjKlMnOpQrStUvWxYz0123456789_-AbCde";

    @BeforeEach void setup() {
        reset(repo, issuer); data.active = true; data.forced = false; data.role = StaffRole.STAFF; data.authVersion = 1; data.readFailure = false;
        data.attempts = new jp.jobridge.attendance.model.LoginAttemptState(0, null); data.hash = HASH; data.transactionFailure = null;
        when(repo.detail(any(), eq(101L), any())).thenReturn(new Detail(Status.SUCCESS, U, List.of(H)));
        when(issuer.available()).thenReturn(true);
        when(issuer.held(101L)).thenReturn(QrCredentialIssuer.Held.NONE);
    }
    private MockHttpSession session() {
        var principal = data.principal(); var s = new MockHttpSession();
        s.setAttribute(SessionService.ATTRIBUTE, sessions.open(principal));
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of(new SimpleGrantedAuthority(principal.role().authorityName()))));
        s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, ctx); return s;
    }
    private static String body(MvcResult r) throws Exception { return r.getResponse().getContentAsString(StandardCharsets.UTF_8); }

    @Test void notLoggedInIsRefused() throws Exception {
        mvc.perform(get("/users/101/qr")).andExpect(status().isUnauthorized());
        mvc.perform(post("/users/101/qr").with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes")).andExpect(status().isUnauthorized());
        verify(issuer, never()).issueOrReissue(anyLong(), anyLong(), anyLong());
    }
    @Test void manageShowsNotIssuedAndNeverCaches() throws Exception {
        var r = mvc.perform(get("/users/101/qr").session(session())).andExpect(status().isOk()).andExpect(view().name("qr/manage"))
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(model().attribute("held", "NONE")).andReturn();
        assertTrue(body(r).contains("未発行")); assertTrue(body(r).contains("QRを発行する"));
    }
    @Test void manageOffersReissueWhenActiveCredentialExists() throws Exception {
        when(issuer.held(101L)).thenReturn(QrCredentialIssuer.Held.ACTIVE);
        var r = mvc.perform(get("/users/101/qr").session(session())).andExpect(status().isOk()).andReturn();
        assertTrue(body(r).contains("QRを再発行する")); assertTrue(body(r).contains("以前のQR"));
    }
    @Test void postWithoutCsrfIsForbidden() throws Exception {
        mvc.perform(post("/users/101/qr").session(session()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes")).andExpect(status().isForbidden());
        verify(issuer, never()).issueOrReissue(anyLong(), anyLong(), anyLong());
    }
    @Test void postWithoutConfirmationDoesNotIssue() throws Exception {
        var r = mvc.perform(post("/users/101/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED)).andExpect(status().isOk())
                .andExpect(view().name("qr/manage")).andReturn();
        assertTrue(body(r).contains("確認のチェック"));
        verify(issuer, never()).issueOrReissue(anyLong(), anyLong(), anyLong());
    }
    @Test void unexpectedParametersAreRejected() throws Exception {
        mvc.perform(post("/users/101/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes").param("userId", "999"))
                .andExpect(status().isBadRequest()).andExpect(view().name("qr/manage"));
        verify(issuer, never()).issueOrReissue(anyLong(), anyLong(), anyLong());
    }
    @Test void issueShowsTokenAndImageOnceWithoutCaching() throws Exception {
        when(issuer.issueOrReissue(anyLong(), anyLong(), eq(101L))).thenReturn(new QrCredentialIssuer.Result(QrCredentialIssuer.Status.ISSUED, TOKEN));
        var principal = data.principal();
        var r = mvc.perform(post("/users/101/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes"))
                .andExpect(status().isOk()).andExpect(view().name("qr/issued")).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(model().attribute("reissued", false)).andReturn();
        assertTrue(body(r).contains(TOKEN)); assertTrue(body(r).contains("data:image/png;base64,")); assertTrue(body(r).contains("一度だけ"));
        verify(issuer).issueOrReissue(principal.staffId(), principal.authVersion(), 101L);
        // the page is not repeatable: opening the management page afterwards never contains the token
        var again = mvc.perform(get("/users/101/qr").session(session())).andReturn();
        assertFalse(body(again).contains(TOKEN));
    }
    @Test void reissueIsLabelledAndAdminMayDoIt() throws Exception {
        data.role = StaffRole.ADMIN;
        when(issuer.issueOrReissue(anyLong(), anyLong(), eq(101L))).thenReturn(new QrCredentialIssuer.Result(QrCredentialIssuer.Status.REISSUED, TOKEN));
        var r = mvc.perform(post("/users/101/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes"))
                .andExpect(status().isOk()).andExpect(model().attribute("reissued", true)).andReturn();
        assertTrue(body(r).contains("再発行しました"));
    }
    @Test void refusedAndUnknownNeverShowAToken() throws Exception {
        for (var status : List.of(QrCredentialIssuer.Status.REFUSED, QrCredentialIssuer.Status.UNKNOWN)) {
            when(issuer.issueOrReissue(anyLong(), anyLong(), eq(101L))).thenReturn(new QrCredentialIssuer.Result(status, null));
            var r = mvc.perform(post("/users/101/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes"))
                    .andExpect(status().isOk()).andExpect(view().name("qr/manage")).andReturn();
            assertFalse(body(r).contains("data:image"));
            assertTrue(body(r).contains(status == QrCredentialIssuer.Status.UNKNOWN ? "自動で再実行しません" : "発行できませんでした"));
        }
    }
    @Test void unknownUserIsNotFoundAndNothingIsIssued() throws Exception {
        when(repo.detail(any(), eq(102L), any())).thenReturn(Detail.failure(Status.NOT_FOUND));
        mvc.perform(get("/users/102/qr").session(session())).andExpect(status().isNotFound());
        mvc.perform(post("/users/102/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes")).andExpect(status().isForbidden());
        verify(issuer, never()).issueOrReissue(anyLong(), anyLong(), anyLong());
    }
    @Test void forcedPasswordChangeCannotIssue() throws Exception {
        data.forced = true;
        mvc.perform(post("/users/101/qr").session(session()).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes"))
                .andExpect(status().is4xxClientError());
        verify(issuer, never()).issueOrReissue(anyLong(), anyLong(), anyLong());
    }
    @Test void nonNumericIdIsNotRoutable() throws Exception {
        mvc.perform(get("/users/abc/qr").session(session())).andExpect(status().is4xxClientError());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean Fixture qrAuthFixture() { return new Fixture(); }
        @Bean @Primary MutableClock qrWebClock() { return new MutableClock(); }
        @Bean UserRepository qrUserRepository() { return mock(UserRepository.class); }
        @Bean QrCredentialIssuer qrIssuer() { return mock(QrCredentialIssuer.class); }
    }
}
