package jp.jobridge.attendance.security;

import java.util.List;
import jp.jobridge.attendance.dto.StaffManagementResult.Listing;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.dto.StaffSummary;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository.Command;
import jp.jobridge.attendance.repository.StaffManagementRepository.Action;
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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Full existing filter chain + fake auth fixture + mocked management contract. No DB. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(StaffManagementWebTests.Fixtures.class)
class StaffManagementWebTests {
    @Autowired MockMvc mvc;
    @Autowired Fixture data;
    @Autowired StaffManagementRepository management;
    private static final String NEW="synthetic-management-password";
    @BeforeEach void setup() {
        reset(management); data.active=true;data.forced=false;data.role=StaffRole.ADMIN;data.authVersion=1;data.readFailure=false;data.attempts=new jp.jobridge.attendance.model.LoginAttemptState(0,null);data.hash=jp.jobridge.attendance.service.AuthenticationServiceTests.HASH;data.transactionFailure=null;
        when(management.list(any(),any())).thenReturn(new Listing(Status.SUCCESS,List.of(new StaffSummary(1,"fictional","管理者",StaffRole.ADMIN,true,1),new StaffSummary(2,"target","<script>test</script>",StaffRole.STAFF,false,4))));
        when(management.change(any(),any(),any(),nullable(String.class))).thenReturn(Status.SUCCESS);
    }
    private MockHttpSession login() throws Exception {return (MockHttpSession)mvc.perform(post("/login").with(csrf()).param("loginId","fictional").param("password",OLD)).andExpect(status().isSeeOther()).andReturn().getRequest().getSession(false);}
    @Test void anonymousCannotListOrWrite() throws Exception {mvc.perform(get("/admin/staff")).andExpect(status().isUnauthorized());mvc.perform(post("/admin/staff/deactivate").with(csrf()).param("id","2").param("version","4")).andExpect(status().isUnauthorized());verifyNoInteractions(management);}
    @Test void ordinaryStaffCannotDirectlyAccessManagement() throws Exception {data.role=StaffRole.STAFF;var s=login();mvc.perform(get("/admin/staff").session(s)).andExpect(status().isForbidden());mvc.perform(post("/admin/staff/name").session(s).with(csrf()).param("id","1").param("version","1").param("name","New")).andExpect(status().isForbidden());verifyNoInteractions(management);}
    @Test void forcedAdminCannotAccessManagement() throws Exception {data.forced=true;var s=login();mvc.perform(get("/admin/staff").session(s)).andExpect(status().isForbidden());verifyNoInteractions(management);}
    @Test void staleSessionCannotAccessManagement() throws Exception {var s=login();data.authVersion++;mvc.perform(get("/admin/staff").session(s)).andExpect(status().isUnauthorized());verifyNoInteractions(management);}
    @Test void listShowsInactiveAndEscapesName() throws Exception {var result=mvc.perform(get("/admin/staff").session(login())).andExpect(status().isOk()).andExpect(view().name("staff/list")).andReturn();var body=result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);assertTrue(body.contains("無効"));assertFalse(body.contains("<script>test</script>"));assertFalse(body.contains(OLD));assertFalse(body.contains(jp.jobridge.attendance.service.AuthenticationServiceTests.HASH));}
    @Test void formsContainCsrfAndNoPasswordValues() throws Exception {var result=mvc.perform(get("/admin/staff/new").session(login())).andExpect(status().isOk()).andExpect(view().name("staff/form")).andReturn();String body=result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);assertTrue(body.contains("name=\"_csrf\""));assertFalse(body.contains(OLD));assertFalse(body.contains(NEW));}
    @Test void missingCsrfDeniesWrite() throws Exception {mvc.perform(post("/admin/staff/name").session(login()).param("id","2").param("version","4").param("name","New")).andExpect(status().isForbidden());verifyNoInteractions(management);}
    @Test void validRenameUsesVersionAndRemoteAddressNotHeader() throws Exception {
        mvc.perform(post("/admin/staff/name").session(login()).with(csrf()).param("id","2").param("version","4").param("name","New").header("X-Forwarded-For","198.51.100.5").with(req->{req.setRemoteAddr("192.0.2.8");return req;})).andExpect(status().isSeeOther()).andExpect(header().string("Location","/admin/staff"));
        verify(management).change(any(),eq(new Command(Action.RENAME,2,4,null,"New",null,null)),any(),eq("192.0.2.8"));
    }
    @Test void selfDeactivationAndResetDenied() throws Exception {var s=login();mvc.perform(post("/admin/staff/deactivate").session(s).with(csrf()).param("id","1").param("version","1")).andExpect(status().isForbidden());mvc.perform(post("/admin/staff/reset-password").session(s).with(csrf()).param("id","1").param("version","1").param("password",NEW).param("confirmation",NEW)).andExpect(status().isForbidden());verifyNoInteractions(management);}
    @Test void conflictDoesNotEchoInput() throws Exception {when(management.change(any(),any(),any(),nullable(String.class))).thenReturn(Status.CONFLICT);var response=mvc.perform(post("/admin/staff/reset-password").session(login()).with(csrf()).param("id","2").param("version","4").param("password",NEW).param("confirmation",NEW)).andExpect(status().isConflict()).andReturn().getResponse();assertFalse(response.getContentAsString().contains(NEW));}
    @Test void unknownCommitClosesOriginAndNeverRetries() throws Exception {when(management.change(any(),any(),any(),nullable(String.class))).thenReturn(Status.COMMIT_UNKNOWN);var s=login();mvc.perform(post("/admin/staff/name").session(s).with(csrf()).param("id","2").param("version","4").param("name","New")).andExpect(status().isInternalServerError());assertTrue(s.isInvalid());verify(management,times(1)).change(any(),any(),any(),nullable(String.class));}
    @Test void bootstrapAndUnexpectedMethodsRemainDenied() throws Exception {var s=login();mvc.perform(post("/admin/staff/bootstrap").session(s).with(csrf())).andExpect(status().isForbidden());mvc.perform(get("/admin/staff/deactivate").session(s)).andExpect(status().isForbidden());verifyNoInteractions(management);}
    @TestConfiguration(proxyBeanMethods=false)
    static class Fixtures {
        @Bean Fixture authFixture(){return new Fixture();}
        @Bean @Primary MutableClock staffManagementClock(){return new MutableClock();}
        @Bean StaffManagementRepository staffManagementRepository(){return mock(StaffManagementRepository.class);}
    }
}
