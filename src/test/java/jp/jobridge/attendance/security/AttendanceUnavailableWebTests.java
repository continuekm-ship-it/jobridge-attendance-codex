package jp.jobridge.attendance.security;
import java.time.*;
import jp.jobridge.attendance.service.AttendanceService;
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
@SpringBootTest @AutoConfigureMockMvc @Import(AttendanceUnavailableWebTests.Fixtures.class)
class AttendanceUnavailableWebTests {
    @Autowired MockMvc mvc;@Autowired AttendanceService attendance;@Autowired Fixture staff;
    @Test void allTenRoutesClosedWithoutAttendanceRepository()throws Exception{
        assertFalse(attendance.available());staff.role=jp.jobridge.attendance.model.StaffRole.ADMIN;
        var s=(MockHttpSession)mvc.perform(post("/login").with(csrf()).param("loginId","fictional").param("password",OLD)).andExpect(status().isSeeOther()).andReturn().getRequest().getSession(false);
        for(String path:new String[]{"/attendance","/attendance/new","/attendance/1/edit","/attendance/1","/attendance/1/history","/attendance/deleted"})mvc.perform(get(path).session(s)).andExpect(status().isForbidden());
        for(String path:new String[]{"/attendance","/attendance/1","/attendance/1/delete","/attendance/1/restore"})mvc.perform(post(path).session(s).with(csrf())).andExpect(status().isForbidden());
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {@Bean Fixture noAttendanceAuthFixture(){return new Fixture();}@Bean @Primary MutableClock noAttendanceClock(){return new MutableClock();}}
}
