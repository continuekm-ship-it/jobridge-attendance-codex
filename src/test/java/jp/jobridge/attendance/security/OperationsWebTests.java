package jp.jobridge.attendance.security;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.operations.*;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.operations.OperationAuditPolicy;
import jp.jobridge.attendance.service.operations.OperationsService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Existing Spring MVC/security/Thymeleaf stack, fixtures only. No data source. */
@SpringBootTest @AutoConfigureMockMvc @Import({DashboardUnavailableWebTests.Fixtures.class,OperationsWebTests.Fixtures.class})
class OperationsWebTests {
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired Fake repo;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.ADMIN;staff.authVersion=1;staff.readFailure=false;repo.reset();}
    private MockHttpSession session(){return ReportWebTests.session(staff,sessions);}
    static String html(MvcResult r)throws Exception{return ReportWebTests.html(r);}
    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder change(String key,String value,String version){
        return post("/admin/settings").contentType(MediaType.APPLICATION_FORM_URLENCODED).param("key",key).param("value",value).param("version",version);
    }
    @Test void imp08T01AdminSettingsViewFixedRulesAndCsrf()throws Exception{
        var r=mvc.perform(get("/admin/settings").session(session())).andExpect(status().isOk())
                .andExpect(view().name("operations")).andExpect(header().string("Cache-Control","no-store")).andReturn();
        String h=html(r);assertTrue(h.contains("通知音"));assertTrue(h.contains("固定安全ルール"));
        assertTrue(h.contains("NOTIFICATION_SOUND"));assertTrue(h.contains("_csrf"));
        assertTrue(h.contains("attendance-polling.js"));assertEquals(1,repo.reads);
    }
    @Test void imp08T02SettingPostUsesCsrfAndRedirectOnlyOnConfirmed()throws Exception{
        var s=session();mvc.perform(change("NOTIFICATION_SOUND","false","4").session(s)).andExpect(status().isForbidden());
        assertEquals(0,repo.writes);
        mvc.perform(change("NOTIFICATION_SOUND","false","4").session(s).with(csrf())).andExpect(status().isSeeOther())
                .andExpect(header().string("Location","/admin/settings"));
        assertEquals(1,repo.writes);
    }
    @Test void imp08T03OrdinaryStaffDeniedSettingsAndLogs()throws Exception{
        staff.role=StaffRole.STAFF;var s=session();
        mvc.perform(get("/admin/settings").session(s)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/logs").session(s)).andExpect(status().isForbidden());
        mvc.perform(change("NOTIFICATION_SOUND","true","4").session(s).with(csrf())).andExpect(status().isForbidden());
        assertEquals(0,repo.reads);assertEquals(0,repo.writes);
    }
    @Test void imp08T04T05T08StrictInputNoSecretOrFixedChange()throws Exception{
        var s=session();
        for(String key:List.of("DB_URL","SESSION_TIMEOUT","BACKUP_PATH"))
            mvc.perform(change(key,"true","4").session(s).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(change("NOTIFICATION_SOUND","TRUE","4").session(s).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(change("NOTIFICATION_SOUND","true","4").param("value","false").session(s).with(csrf())).andExpect(status().isBadRequest());
        assertEquals(0,repo.reads);assertEquals(0,repo.writes);
    }
    @Test void imp08T06ConflictAndUnknownNeverRedirect()throws Exception{
        var s=session();
        mvc.perform(change("NOTIFICATION_SOUND","true","3").session(s).with(csrf())).andExpect(status().isConflict());
        assertEquals(0,repo.writes);
        repo.outcome=SettingsRepository.Outcome.UNKNOWN;
        var r=mvc.perform(change("NOTIFICATION_SOUND","true","4").session(s).with(csrf())).andExpect(status().isServiceUnavailable()).andReturn();
        assertTrue(html(r).contains("再送しない"));assertEquals(1,repo.writes);
    }
    @Test void imp08T12LogSearchSafeProjectionAndUnknownFilterRejected()throws Exception{
        var s=session();var r=mvc.perform(get("/admin/logs").session(s).param("kind","BACKUP").param("result","FAILURE"))
                .andExpect(status().isOk()).andReturn();
        assertTrue(html(r).contains("BACKUP"));assertTrue(html(r).contains("FAILURE"));
        assertFalse(html(r).contains("passwordHash"));assertEquals(1,repo.reads);
        mvc.perform(get("/admin/logs").session(s).param("kind","arbitrary")).andExpect(status().isBadRequest());
        mvc.perform(get("/admin/logs").session(s).param("from","2026-12-16")).andExpect(status().isBadRequest());
        assertEquals(1,repo.reads);
    }
    @Test void imp08T13TerminalAnonymousForcedAndWrongMethodDenied()throws Exception{
        for(String path:List.of("/admin/settings","/admin/logs","/backups")){
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).with(user("terminal").roles("TERMINAL"))).andExpect(status().isForbidden());
        }
        staff.forced=true;mvc.perform(get("/backups").session(session())).andExpect(status().isForbidden());
        assertEquals(0,repo.reads);
    }
    @Test void imp08T18ManualBackupClosedAndHistoryVisibleToStaff()throws Exception{
        staff.role=StaffRole.STAFF;var s=session();
        var r=mvc.perform(get("/backups").session(s)).andExpect(status().isOk()).andReturn();
        assertTrue(html(r).contains("実バックアップ実行は未接続"));assertTrue(html(r).contains("未確認"));
        assertFalse(html(r).contains("/admin/settings"));
        mvc.perform(post("/backups/run").session(s)).andExpect(status().isForbidden());
        mvc.perform(post("/backups/run").session(s).with(csrf())).andExpect(status().isServiceUnavailable());
        assertEquals(1,repo.reads);assertEquals(0,repo.writes);
    }
    @Test void noRestoreDeleteDownloadOrGenericPostRoute()throws Exception{
        var s=session();
        for(String path:List.of("/backups/restore","/backups/delete","/backups/download","/admin/logs"))
            mvc.perform(post(path).session(s).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get("/backups/download").session(s)).andExpect(status().isForbidden());
        assertEquals(0,repo.reads);assertEquals(0,repo.writes);
    }
    @Test void revokedDuringReadDoesNotRenderPrivateHistory()throws Exception{
        var s=session();repo.afterRead=()->staff.authVersion++;
        var r=mvc.perform(get("/admin/logs").session(s)).andExpect(status().isForbidden()).andReturn();
        assertFalse(html(r).contains("ログ検索"));assertTrue(s.isInvalid());
    }
    @Test void independentSessionCheckScriptStillRequiresStaffPermission()throws Exception{
        mvc.perform(get("/js/attendance-polling.js").session(session())).andExpect(status().isOk());
        mvc.perform(get("/dashboard").session(session())).andExpect(status().isForbidden());
        mvc.perform(get("/js/attendance-polling.js").with(user("terminal").roles("TERMINAL"))).andExpect(status().isForbidden());
    }
    static final class Fake implements OperationsReadRepository,SettingsRepository{
        int reads,writes;Runnable afterRead;Outcome outcome;
        void reset(){reads=0;writes=0;afterRead=()->{};outcome=Outcome.COMMITTED;}
        public Read<Setting> settings(StaffPrincipal a,Instant requested){reads++;afterRead.run();return new Read<>(State.READY,new Setting(true,4,requested));}
        public Read<AuditPage> audit(StaffPrincipal a,AuditQuery q,Instant requested){
            reads++;afterRead.run();return new Read<>(State.READY,new AuditPage(List.of(new AuditRow(1,requested,
                    new OperationAuditPolicy.Actor(OperationAuditPolicy.Subject.SYSTEM,null),AuditKind.BACKUP,OperationAuditPolicy.Result.FAILURE,null)),false));
        }
        public Read<BackupPage> backups(StaffPrincipal a,Instant requested){
            reads++;afterRead.run();return new Read<>(State.READY,new BackupPage(List.of(new BackupRow(1,Mode.AUTO,null,
                    requested.minusSeconds(10),requested,HistoryResult.SUCCESS,false,false)),false,null,null,null,null,false));
        }
        public Outcome change(Update update){writes++;return outcome;}
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {
        @Bean Fake operationsFixture(){return new Fake();}
    }
}

@SpringBootTest @AutoConfigureMockMvc @Import(DashboardUnavailableWebTests.Fixtures.class)
class OperationsUnavailableWebTests{
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired OperationsService operations;
    @BeforeEach void reset(){staff.active=true;staff.forced=false;staff.role=StaffRole.ADMIN;staff.authVersion=1;staff.readFailure=false;}
    @Test void unavailableAdapterNoFabricatedSettingsLogOrHistory()throws Exception{
        assertFalse(operations.readAvailable());
        var s=ReportWebTests.session(staff,sessions);
        for(String path:List.of("/admin/settings","/admin/logs","/backups")){
            var r=mvc.perform(get(path).session(s)).andExpect(status().isServiceUnavailable()).andReturn();
            String h=OperationsWebTests.html(r);assertTrue(h.contains("UNAVAILABLE"));assertFalse(h.contains("private-content"));
        }
    }
    @Test void unavailableAdapterDoesNotOpenSharedScriptOrManual()throws Exception{
        var s=ReportWebTests.session(staff,sessions);
        mvc.perform(get("/js/attendance-polling.js").session(s)).andExpect(status().isForbidden());
        mvc.perform(post("/backups/run").session(s).with(csrf())).andExpect(status().isServiceUnavailable());
    }
}
