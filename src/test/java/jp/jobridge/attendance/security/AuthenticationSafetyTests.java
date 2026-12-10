package jp.jobridge.attendance.security;

import jp.jobridge.attendance.config.DatabaseConfigTests;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AuthenticationSafetyTests {
    @Autowired ConfigurableApplicationContext context;
    @Autowired MockMvc mvc;

    @Test void x01FailsClosedWithoutRepositories() throws Exception {
        mvc.perform(post("/login").with(csrf()).param("loginId", "fictional").param("password", OLD))
                .andExpect(status().isServiceUnavailable());
    }

    @Test void x02LeavesDbAndFlywayInfrastructureDisabled() {
        DatabaseConfigTests.assertDatabaseInfrastructureAbsent(context);
        assertEquals("false", context.getEnvironment().getProperty("spring.flyway.enabled"));
        assertEquals("never", context.getEnvironment().getProperty("spring.sql.init.mode"));
    }

    @Test void x03HasNoDefaultUserOrBasicBypass() throws Exception {
        assertTrue(context.getBeansOfType(UserDetailsService.class).isEmpty());
        mvc.perform(get("/session/status").with(httpBasic("user", OLD)))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist("WWW-Authenticate"));
    }

    @Test void x04ProductionContextHasNoMockRepository() {
        assertTrue(context.getBeansOfType(StaffRepository.class).isEmpty());
        assertTrue(context.getBeansOfType(AuthenticationStateRepository.class).isEmpty());
    }

    @Test void x05FailureDoesNotEchoCredentialOrPutItInSession() throws Exception {
        var response = mvc.perform(post("/login").with(csrf()).param("loginId", "fictional").param("password", OLD))
                .andExpect(status().isServiceUnavailable()).andReturn();
        assertFalse(response.getResponse().getContentAsString().contains(OLD));
        var session = response.getRequest().getSession(false);
        assertTrue(session == null || session.getAttribute("SPRING_SECURITY_CONTEXT") == null);
    }
}
