package jp.jobridge.attendance.security;
import jp.jobridge.attendance.service.ScheduleService;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.AuthenticationServiceTests.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest @AutoConfigureMockMvc @Import(ScheduleUnavailableWebTests.Fixtures.class)
class ScheduleUnavailableWebTests {
    @Autowired MockMvc mvc; @Autowired ScheduleService schedules;
    @Test void noScheduleRepositoryKeepsAllRoutesClosed()throws Exception{
        assertFalse(schedules.available());var s=(MockHttpSession)mvc.perform(post("/login").with(csrf()).param("loginId","fictional").param("password",OLD)).andExpect(status().isSeeOther()).andReturn().getRequest().getSession(false);
        for(String path:new String[]{"/schedules","/schedules/daily"})mvc.perform(get(path).session(s).param("userId","1")).andExpect(status().isForbidden());
        for(String path:new String[]{"/schedules","/schedules/1","/schedules/daily","/schedules/daily/1"})mvc.perform(post(path).session(s).with(csrf())).andExpect(status().isForbidden());
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {@Bean Fixture noScheduleAuthFixture(){return new Fixture();}@Bean @Primary MutableClock noScheduleClock(){return new MutableClock();}}
}
