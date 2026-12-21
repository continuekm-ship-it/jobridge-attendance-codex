package jp.jobridge.attendance.security;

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
import jp.jobridge.attendance.service.SessionService;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Normal start-up registers no QrCredentialIssuer: the QR pages stay denied even for a signed-in staff member. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(QrCredentialUnavailableWebTests.Fixtures.class)
class QrCredentialUnavailableWebTests {
    @Autowired MockMvc mvc;
    @Autowired Fixture data;
    @Autowired SessionService sessions;
    @Autowired UserRepository repo;

    @Test void qrPagesAreDeniedWithoutAnIssuer() throws Exception {
        var start = LocalDate.of(2026, 12, 1);
        var user = new User(101, "架空利用者", "カクウ", start, null, UserStatus.ACTIVE, 4, 0, 0);
        when(repo.detail(any(), eq(101L), any())).thenReturn(new Detail(Status.SUCCESS, user, List.of(new UserStatusHistory(11, 101, start, UserStatus.ACTIVE, start, null, 1, 0))));
        data.active = true; data.forced = false; data.role = StaffRole.ADMIN;
        var principal = data.principal(); var s = new MockHttpSession();
        s.setAttribute(SessionService.ATTRIBUTE, sessions.open(principal));
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of(new SimpleGrantedAuthority(principal.role().authorityName()))));
        s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, ctx);
        mvc.perform(get("/users/101/qr").session(s)).andExpect(status().isForbidden());
        mvc.perform(post("/users/101/qr").session(s).with(csrf()).contentType(MediaType.APPLICATION_FORM_URLENCODED).param("confirm", "yes")).andExpect(status().isForbidden());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean Fixture qrOffAuthFixture() { return new Fixture(); }
        @Bean @Primary MutableClock qrOffClock() { return new MutableClock(); }
        @Bean UserRepository qrOffUserRepository() { return mock(UserRepository.class); }
    }
}
