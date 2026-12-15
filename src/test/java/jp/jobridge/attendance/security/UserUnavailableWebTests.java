package jp.jobridge.attendance.security;

import jp.jobridge.attendance.service.UserService;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Existing full filter chain with synthetic staff but no UserRepository. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(UserUnavailableWebTests.Fixtures.class)
class UserUnavailableWebTests {
    @Autowired MockMvc mvc;
    @Autowired UserService users;
    @Test void noUserRepositoryKeepsAllUserRoutesClosed() throws Exception {
        assertFalse(users.available());
        var s=(MockHttpSession)mvc.perform(post("/login").with(csrf()).param("loginId","fictional").param("password",OLD))
                .andExpect(status().isSeeOther()).andReturn().getRequest().getSession(false);
        for(String path:new String[]{"/users","/users/new","/users/101","/users/101/edit"})
            mvc.perform(get(path).session(s)).andExpect(status().isForbidden());
        for(String path:new String[]{"/users","/users/101"})
            mvc.perform(post(path).session(s).with(csrf())).andExpect(status().isForbidden());
    }
    @TestConfiguration(proxyBeanMethods=false)
    static class Fixtures {
        @Bean Fixture noUserAuthFixture(){return new Fixture();}
        @Bean @Primary MutableClock noUserWebClock(){return new MutableClock();}
    }
}
