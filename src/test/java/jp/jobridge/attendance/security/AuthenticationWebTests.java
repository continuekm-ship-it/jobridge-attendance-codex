package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import jakarta.servlet.ServletContext;
import jakarta.servlet.SessionCookieConfig;
import jakarta.servlet.SessionTrackingMode;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.model.LoginAttemptState;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Import(AuthenticationWebTests.Fixtures.class)
class AuthenticationWebTests {
    @Autowired MockMvc mvc;
    @Autowired Fixture data;
    @Autowired @Qualifier("staffSessionCookies") ServletContextInitializer cookies;

    @BeforeEach void reset() {
        org.mockito.Mockito.reset(data);
        data.active = true;
        data.forced = false;
        data.readFailure = false;
        data.role = StaffRole.STAFF;
        data.authVersion = 1;
        data.attempts = new jp.jobridge.attendance.model.LoginAttemptState(0, null);
        data.hash = HASH;
        data.transactionFailure = null;
    }

    @Test void w01RendersLoginWithCsrfAndNoSecretValue() throws Exception {
        mvc.perform(get("/login")).andExpect(status().isOk())
                .andExpect(view().name("auth/login"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"_csrf\"")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(OLD))));
    }

    @Test void w02LogsInThroughRealProvider() throws Exception {
        var session = signIn();
        mvc.perform(get("/session/status").session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false));
    }

    @Test void w03UnifiesExternalCredentialFailures() throws Exception {
        assertUnifiedFailure("unknown", OLD);
        data.active = false;
        assertUnifiedFailure("fictional", OLD);
        data.active = true;
        data.attempts = new LoginAttemptState(5, Instant.parse("2026-12-08T00:05:00Z"));
        assertUnifiedFailure("fictional", OLD);
        data.attempts = new LoginAttemptState(0, null);
        assertUnifiedFailure("fictional", "synthetic wrong password");
        data.hash = "synthetic unsupported stored hash";
        assertUnifiedFailure("fictional", OLD);
    }

    private void assertUnifiedFailure(String id, String password) throws Exception {
        var result = mvc.perform(login(id, password)).andExpect(status().isUnauthorized())
                .andExpect(view().name("auth/login"))
                .andExpect(model().attribute("errorCode", Status.AUTH_FAILED))
                .andExpect(header().doesNotExist("Location")).andReturn();
        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(body.contains("<p role=\"alert\">ログインできませんでした。</p>"));
        for (String concealed : new String[]{id, password, HASH, data.hash, "架空職員",
                "UNKNOWN_LOGIN", "INACTIVE", "LOCKED", "INVALID_HASH"}) {
            assertFalse(body.contains(concealed), "Credential or account details were rendered");
        }
        var session = result.getRequest().getSession(false);
        if (session != null) {
            assertNull(session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY));
            mvc.perform(get("/session/status").session((MockHttpSession) session))
                    .andExpect(status().isUnauthorized());
        }
    }

    @Test void w04RejectsUnauthenticatedApi() throws Exception {
        mvc.perform(get("/session/status")).andExpect(status().isUnauthorized());
    }

    @Test void w05DeniesUnknownRoutesAndMethods() throws Exception {
        var session = signIn();
        mvc.perform(get("/admin/staff").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/session/status").session(session).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/logout").session(session)).andExpect(status().isForbidden());
    }

    @Test void w06RequiresLoginCsrf() throws Exception {
        mvc.perform(post("/login").param("loginId", "fictional").param("password", OLD))
                .andExpect(status().isForbidden());
    }

    @Test void w07RequiresPasswordCsrf() throws Exception {
        mvc.perform(post("/password").session(signIn())).andExpect(status().isForbidden());
    }

    @Test void w08RequiresLogoutCsrf() throws Exception {
        mvc.perform(post("/logout").session(signIn())).andExpect(status().isForbidden());
    }

    @Test void w09RequiresContinueCsrf() throws Exception {
        mvc.perform(post("/session/continue").session(signIn())).andExpect(status().isForbidden());
    }

    @Test void w10RotatesExistingSessionId() throws Exception {
        var old = new MockHttpSession();
        String oldId = old.getId();
        var result = mvc.perform(login("fictional", OLD).session(old)).andExpect(status().isSeeOther()).andReturn();
        assertNotEquals(oldId, result.getRequest().getSession(false).getId());
    }

    @Test void w11RedirectsForcedChangeToPassword() throws Exception {
        data.forced = true;
        var result = mvc.perform(login("fictional", OLD)).andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/password")).andReturn();
        mvc.perform(get("/password").session(session(result))).andExpect(status().isOk())
                .andExpect(view().name("auth/password"));
    }

    @Test void w12ForcedChangeDeniesBusinessButPermitsSessionActions() throws Exception {
        data.forced = true;
        var session = session(mvc.perform(login("fictional", OLD)).andReturn());
        mvc.perform(get("/admin/staff").session(session)).andExpect(status().isForbidden());
        mvc.perform(post("/session/continue").session(session).with(csrf())).andExpect(status().isOk());
    }

    @Test void w13KeepsRoleBoundaryWithoutOpeningAdminRoutes() throws Exception {
        var policy = new AuthorizationPolicy();
        assertTrue(policy.isAllowed(ActorType.STAFF, StaffRole.ADMIN, false, Permission.LIST_STAFF));
        assertFalse(policy.isAllowed(ActorType.STAFF, StaffRole.STAFF, false, Permission.LIST_STAFF));
        data.role = StaffRole.ADMIN;
        mvc.perform(get("/admin/staff").session(signIn())).andExpect(status().isForbidden());
    }

    @Test void w14TerminalIdentityCannotActAsStaff() throws Exception {
        mvc.perform(get("/session/status").with(user("terminal").roles("TERMINAL")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/qr/punch").with(csrf())).andExpect(status().isUnauthorized());
    }

    @Test void w15LogoutInvalidatesSessionButNotOtherDevice() throws Exception {
        var session = signIn();
        var other = signIn();
        mvc.perform(post("/logout").session(session).with(csrf())).andExpect(status().isSeeOther());
        assertTrue(session.isInvalid());
        mvc.perform(get("/session/status").session(new MockHttpSession(null, session.getId())))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/session/status").session(other)).andExpect(status().isOk());
    }

    @Test void w16SetsNoStoreFixedLocationAndCookiePolicy() throws Exception {
        var signedIn = mvc.perform(login("fictional", OLD).secure(true)
                        .param("next", "https://untrusted.invalid"))
                .andExpect(header().string("Location", "/session/status"))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();
        var session = session(signedIn);
        var urlSession = mvc.perform(get("/session/status;jsessionid=" + session.getId()))
                .andExpect(status().is4xxClientError()).andReturn();
        assertFalse(urlSession.getResponse().getContentAsString().contains("mustChangePassword"));
        var passwordPage = mvc.perform(get("/password").secure(true).session(session))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();
        var denied = mvc.perform(post("/password").secure(true).session(session).with(csrf())
                        .param("currentPassword", OLD).param("newPassword", NEW)
                        .param("confirmation", OLD))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andReturn();
        for (MvcResult result : new MvcResult[]{signedIn, passwordPage, denied}) {
            String response = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertFalse(response.contains(OLD) || response.contains(NEW) || response.contains(HASH));
            assertFalse(response.contains(";jsessionid="));
        }
        var context = mock(ServletContext.class);
        var cookie = mock(SessionCookieConfig.class);
        when(context.getSessionCookieConfig()).thenReturn(cookie);
        cookies.onStartup(context);
        verify(context).setSessionTrackingModes(Set.of(SessionTrackingMode.COOKIE));
        verify(cookie).setHttpOnly(true);
        verify(cookie).setAttribute("SameSite", "Lax");
    }

    @Test void c06SuccessfulChangeInvalidatesOriginAndPriorVersionOnOtherDevice() throws Exception {
        var origin = signIn();
        var other = signIn();
        assertNotEquals(origin.getId(), other.getId());
        String oldId = origin.getId();
        long oldVersion = data.authVersion;
        mvc.perform(passwordChange(origin)).andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/login"));
        assertEquals(oldVersion + 1, data.authVersion);
        assertTrue(origin.isInvalid());
        assertFalse(other.isInvalid());
        mvc.perform(get("/session/status").session(new MockHttpSession(null, oldId)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/session/status").session(other)).andExpect(status().isUnauthorized());
        assertTrue(other.isInvalid());
        var newLogin = mvc.perform(login("fictional", NEW)).andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/session/status")).andReturn();
        mvc.perform(get("/session/status").session(session(newLogin))).andExpect(status().isOk());
        assertUnifiedFailure("fictional", OLD);
    }

    @Test void c06UncertainCommitInvalidatesOnlyOriginUntilAuthoritativeCheck() throws Exception {
        var origin = signIn();
        var other = signIn();
        data.transactionFailure = jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome.ROLLED_BACK;
        mvc.perform(passwordChange(origin)).andExpect(status().isInternalServerError());
        assertFalse(origin.isInvalid());
        data.transactionFailure = jp.jobridge.attendance.repository.AuthenticationStateRepository.Outcome.COMMIT_UNKNOWN;
        mvc.perform(passwordChange(origin)).andExpect(status().isInternalServerError());
        assertTrue(origin.isInvalid());
        mvc.perform(get("/session/status").session(other)).andExpect(status().isOk());
        data.authVersion++;
        mvc.perform(get("/session/status").session(other)).andExpect(status().isUnauthorized());
    }

    @Test void c06UncertainMismatchClosesOriginAndChecksOtherDevicesAgainstLatestAccount() throws Exception {
        var origin = signIn();
        var other = signIn();
        var third = signIn();
        String oldId = origin.getId();
        long version = data.authVersion;
        mvc.perform(passwordChange(origin, "wrong")).andExpect(status().isUnauthorized())
                .andExpect(model().attribute("errorCode", Status.AUTH_FAILED));
        assertFalse(origin.isInvalid());
        mvc.perform(get("/session/status").session(other)).andExpect(status().isOk());

        data.transactionFailure = Outcome.COMMIT_UNKNOWN;
        mvc.perform(passwordChange(origin, "wrong")).andExpect(status().isInternalServerError())
                .andExpect(model().attribute("errorCode", Status.INTERNAL_ERROR))
                .andExpect(header().doesNotExist("Location"));
        assertTrue(origin.isInvalid());
        assertEquals(version, data.authVersion);
        mvc.perform(get("/session/status").session(new MockHttpSession(null, oldId)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/session/status").session(other)).andExpect(status().isOk());
        data.active = false;
        mvc.perform(get("/session/status").session(other)).andExpect(status().isUnauthorized());
        data.active = true;
        data.authVersion++;
        mvc.perform(get("/session/status").session(third)).andExpect(status().isUnauthorized());
    }

    @Test void s07s08ContinueClosesSessionWhenControllerRecheckCannotReadAccount() throws Exception {
        var session = signIn();
        String oldId = session.getId();
        long staffId = data.principal().staffId();
        mvc.perform(post("/session/continue").session(session).with(csrf()))
                .andExpect(handler().methodName("extend"))
                .andExpect(status().isOk());
        assertFalse(session.isInvalid());

        var account = data.findById(staffId);
        doReturn(account)
                .doThrow(new IllegalStateException("Simulated account read failure"))
                .when(data).findById(staffId);
        clearInvocations(data);
        var result = mvc.perform(post("/session/continue").session(session).with(csrf()))
                .andExpect(request().attribute(SessionValidationFilter.STATUS, org.hamcrest.Matchers.notNullValue()))
                .andExpect(handler().methodName("extend"))
                .andExpect(status().isUnauthorized())
                .andReturn();
        verify(data, times(2)).findById(staffId);
        assertTrue(session.isInvalid());
        assertNull(result.getRequest().getSession(false));
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        mvc.perform(get("/session/status").session(new MockHttpSession(null, oldId)))
                .andExpect(status().isUnauthorized());
    }

    private MockHttpServletRequestBuilder passwordChange(MockHttpSession session, String currentPassword) {
        return post("/password").session(session).with(csrf()).param("currentPassword", currentPassword)
                .param("newPassword", NEW).param("confirmation", NEW);
    }

    private MockHttpServletRequestBuilder passwordChange(MockHttpSession session) {
        return passwordChange(session, OLD);
    }

    private MockHttpServletRequestBuilder login(String id, String password) {
        return post("/login").with(csrf()).param("loginId", id).param("password", password);
    }

    private MockHttpSession signIn() throws Exception {
        return session(mvc.perform(login("fictional", OLD)).andExpect(status().isSeeOther()).andReturn());
    }

    private MockHttpSession session(MvcResult result) {
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean Fixture fixture() { return spy(new Fixture()); }
        @Bean @Primary MutableClock authenticationTestClock() { return new MutableClock(); }
    }
}
