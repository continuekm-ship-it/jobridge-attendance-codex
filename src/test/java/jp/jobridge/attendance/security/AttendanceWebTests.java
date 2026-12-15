package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.*;
import jp.jobridge.attendance.dto.UserManagementResult;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.*;
import jp.jobridge.attendance.repository.AttendanceRepository.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;
import jp.jobridge.attendance.service.AuthenticationServiceTests.Fixture;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.OLD;
import static jp.jobridge.attendance.service.AuthenticationServiceTests.HASH;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Real MVC, templates, service and filters. No JDBC, server port, Mockito restubbing or network. */
@SpringBootTest @AutoConfigureMockMvc @Import(AttendanceWebTests.Fixtures.class)
class AttendanceWebTests {
    static final Instant NOW=Instant.parse("2026-12-15T06:00:00Z");
    static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    static final LocalDate DAY=LocalDate.ofInstant(NOW,JST);
    @Autowired MockMvc mvc;@Autowired Fixture staff;@Autowired SessionService sessions;@Autowired Fake repo;
    @Autowired WebClock webClock;
    @BeforeEach void reset(){webClock.now=NOW;staff.active=true;staff.forced=false;staff.role=StaffRole.STAFF;staff.authVersion=1;staff.readFailure=false;staff.attempts=new LoginAttemptState(0,null);staff.hash=HASH;staff.transactionFailure=null;repo.reset();}
    private MockHttpSession session(){var a=staff.principal();var s=new MockHttpSession();s.setAttribute(SessionService.ATTRIBUTE,sessions.open(a));var ctx=SecurityContextHolder.createEmptyContext();ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(a,null,List.of(new SimpleGrantedAuthority(a.role().authorityName()))));s.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,ctx);return s;}
    private MockHttpSession admin(){staff.role=StaffRole.ADMIN;return session();}
    private static String html(MvcResult r)throws Exception{return r.getResponse().getContentAsString(StandardCharsets.UTF_8);}
    private static String token(MvcResult r){String t=(String)r.getModelAndView().getModel().get("token");assertNotNull(t);assertEquals(43,t.length());return t;}
    private record Data(String type,String sm,String start,String em,String end,String contact,String note,String reason,boolean schedule,String ps,String pe){
        Data note(String n){return new Data(type,sm,start,em,end,contact,n,reason,schedule,ps,pe);}
        Data times(String sm,String start,String em,String end){return new Data(type,sm,start,em,end,contact,note,reason,schedule,ps,pe);}
        Data contact(String c){return new Data(type,sm,start,em,end,c,note,reason,schedule,ps,pe);}
        Data schedule(String s,String e){return new Data(type,sm,start,em,end,contact,note,reason,true,s,e);}
    }
    static Data onsite(){return new Data("ONSITE","MINUTE","09:00","MINUTE","14:00","","","",false,"","");}
    static Data remote(){return new Data("REMOTE","MINUTE","09:00","REMOVE","","","","",false,"","");}
    static Data absent(){return new Data("ABSENT","REMOVE","","REMOVE","","","","",false,"","");}
    static Data unchanged(){return new Data("ONSITE","MINUTE","09:00","MINUTE","14:00","","旧備考","理由",false,"","");}
    private MockHttpServletRequestBuilder req(MockHttpSession s,String path,long uid,LocalDate date,Long version,String step,String token,Data d){
        var q=post(path).session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED).with(csrf()).param("userId",Long.toString(uid)).param("date",date.toString()).param("step",step).param("reason",d==null?"架空理由":d.reason());
        if(version!=null)q.param("version",version.toString());if(token!=null)q.param("token",token);
        if(d!=null){q.param("type",d.type()).param("startMode",d.sm()).param("start",d.start()).param("endMode",d.em()).param("end",d.end()).param("contact",d.contact()).param("note",d.note());if(version!=null)q.param("correctSchedule",Boolean.toString(d.schedule())).param("plannedStart",d.ps()).param("plannedEnd",d.pe());}
        return q;
    }
    private String prepare(MockHttpSession s,String path,long uid,LocalDate date,Long version,Data d,boolean warning)throws Exception{var r=mvc.perform(req(s,path,uid,date,version,"PREPARE",null,d)).andExpect(status().isOk()).andExpect(view().name("attendance/confirm")).andExpect(model().attribute("nextStep",warning?"CONFIRM":"SUBMIT")).andReturn();assertTrue(html(r).contains("変更後"));return token(r);}
    private void confirm(MockHttpSession s,String path,long uid,LocalDate date,Long version,String t,Data d)throws Exception{mvc.perform(req(s,path,uid,date,version,"CONFIRM",t,d)).andExpect(status().isOk()).andExpect(model().attribute("nextStep","SUBMIT"));}
    private MvcResult submit(MockHttpSession s,String path,long uid,LocalDate date,Long version,String t,Data d)throws Exception{return mvc.perform(req(s,path,uid,date,version,"SUBMIT",t,d)).andExpect(status().isSeeOther()).andReturn();}
    private Attendance old(boolean deleted){var a=repo.row(42,1,DAY,deleted);repo.rows.put(a.id(),a);return a;}
    private String complete(MockHttpSession s,String path,long uid,LocalDate date,Long version,Data d,boolean warning)throws Exception{String t=prepare(s,path,uid,date,version,d,warning);if(warning)confirm(s,path,uid,date,version,t,d);submit(s,path,uid,date,version,t,d);return t;}
    @Test void listDefaultsToJstTodayAndEmpty()throws Exception{var r=mvc.perform(get("/attendance").session(session())).andExpect(status().isOk()).andExpect(view().name("attendance/list")).andExpect(model().attribute("date",DAY.toString())).andExpect(header().string("Cache-Control","no-store")).andReturn();assertTrue(html(r).contains("記録なしを欠席とは扱いません"));assertTrue(html(r).contains("未確認"));assertEquals(2L,r.getModelAndView().getModel().get("total"));}
    @Test void listDateAndUserFilter()throws Exception{repo.rows.put(42L,repo.row(42,1,DAY,false));repo.rows.put(43L,repo.row(43,2,DAY.minusDays(1),false));var r=mvc.perform(get("/attendance").session(session()).param("date",DAY.minusDays(1).toString()).param("userId","2")).andExpect(status().isOk()).andReturn();assertEquals(1L,r.getModelAndView().getModel().get("total"));assertTrue(html(r).contains(DAY.minusDays(1).toString()));assertTrue(html(r).contains("/attendance/43"));assertFalse(html(r).contains("/attendance/42"));}
    @Test void listPaginationClampedAndStable()throws Exception{for(int i=1;i<=21;i++){repo.users.put((long)i,repo.user(i,UserStatus.ACTIVE));repo.rows.put((long)i,repo.row(i,i,DAY,false));}var r=mvc.perform(get("/attendance").session(session()).param("page","99")).andExpect(status().isOk()).andExpect(model().attribute("page",2L)).andExpect(model().attribute("total",21L)).andReturn();assertTrue(html(r).contains("/attendance/21"));assertFalse(html(r).contains("/attendance/20\""));}
    @Test void deletedListSeparatedAndAdminOnly()throws Exception{old(true);repo.rows.put(43L,repo.row(43,1,DAY,false));var s=session();var a=mvc.perform(get("/attendance").session(s)).andExpect(status().isOk()).andReturn();assertTrue(html(a).contains("/attendance/43"));assertFalse(html(a).contains("/attendance/42"));mvc.perform(get("/attendance/deleted").session(s)).andExpect(status().isForbidden());var r=mvc.perform(get("/attendance/deleted").session(admin())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("/attendance/42"));assertFalse(html(r).contains("/attendance/43"));}
    @Test void selectorIncludesEndedAndSuspended()throws Exception{repo.users.put(2L,repo.user(2,UserStatus.ENDED));repo.users.put(3L,repo.user(3,UserStatus.SUSPENDED));var r=mvc.perform(get("/attendance/new").session(session()).param("userId","2")).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("ENDED"));assertTrue(html(r).contains("SUSPENDED"));assertTrue(html(r).contains("name=\"_csrf\""));assertEquals(2L,((User)r.getModelAndView().getModel().get("selectedUser")).id());}
    @Test void selectorMissingUserAndInvalidPage()throws Exception{var s=session();mvc.perform(get("/attendance/new").session(s).param("userId","999")).andExpect(status().isNotFound());mvc.perform(get("/attendance/new").session(s).param("page","0")).andExpect(status().isBadRequest());mvc.perform(req(s,"/attendance",999,DAY,null,"PREPARE",null,onsite())).andExpect(status().isNotFound());assertEquals(0,repo.calls);}
    @Test void createOnsitePrgAndMethods()throws Exception{var s=session();String t=prepare(s,"/attendance",1,DAY,null,onsite(),false);assertEquals(0,repo.calls);var r=submit(s,"/attendance",1,DAY,null,t,onsite());assertEquals("/attendance/101",r.getResponse().getHeader("Location"));assertEquals(RegistrationMethod.MANUAL,repo.saved.startMethod());assertEquals(AttendanceType.ONSITE,repo.saved.attendanceType());assertEquals(1,repo.writes);}
    @Test void createRemoteAndOpenEnd()throws Exception{complete(session(),"/attendance",1,DAY,null,remote(),false);assertEquals(AttendanceType.REMOTE,repo.saved.attendanceType());assertNull(repo.saved.actualEndAtEpochS());assertNull(repo.saved.endMethod());}
    @Test void atdT23CreateAbsentThreeContactStates()throws Exception{for(String c:List.of("","CONTACTED","NOT_CONTACTED")){repo.reset();complete(session(),"/attendance",1,DAY,null,absent().contact(c),false);assertEquals(c.isEmpty()?null:c,repo.saved.contactStatus());assertNull(repo.saved.actualStartAtEpochS());assertNull(repo.saved.startMethod());}}
    @Test void atdT15SameTimeRequiresConfirmation()throws Exception{var s=session();var d=onsite().times("MINUTE","09:00","MINUTE","09:00");String t=prepare(s,"/attendance",1,DAY,null,d,true);mvc.perform(req(s,"/attendance",1,DAY,null,"SUBMIT",t,d)).andExpect(status().isConflict());assertEquals(0,repo.calls);confirm(s,"/attendance",1,DAY,null,t,d);assertEquals(0,repo.calls);submit(s,"/attendance",1,DAY,null,t,d);assertEquals(1,repo.writes);}
    @Test void pastAndMissingHistoryWarningVisible()throws Exception{repo.noHistory=true;var s=session();var r=mvc.perform(req(s,"/attendance",1,DAY.minusDays(1),null,"PREPARE",null,onsite())).andExpect(status().isOk()).andExpect(model().attribute("nextStep","CONFIRM")).andReturn();assertTrue(html(r).contains("対象日の在籍履歴が不明"));assertTrue(html(r).contains("過去の予定を完全に復元"));assertEquals(0,repo.calls);}
    @Test void correctionKeepsSecondsMethodsAndStoredSchedule()throws Exception{var old=old(false);var s=session();var form=mvc.perform(get("/attendance/42/edit").session(s)).andExpect(status().isOk()).andReturn();assertTrue(html(form).contains("09:00:37"));complete(s,"/attendance/42",1,DAY,2L,unchanged().note("変更備考"),true);assertEquals(old.actualStartAtEpochS(),repo.saved.actualStartAtEpochS());assertEquals(old.actualEndAtEpochS(),repo.saved.actualEndAtEpochS());assertEquals(RegistrationMethod.QR,repo.saved.startMethod());assertEquals(RegistrationMethod.QR,repo.saved.endMethod());assertEquals(old.scheduledStartTime(),repo.saved.scheduledStartTime());}
    @Test void correctionExplicitMinuteAndSecond()throws Exception{old(false);complete(session(),"/attendance/42",1,DAY,2L,unchanged().times("SECOND","09:00:58","MINUTE","14:01"),true);assertEquals(58,Instant.ofEpochSecond(repo.saved.actualStartAtEpochS()).atZone(JST).getSecond());assertEquals(0,Instant.ofEpochSecond(repo.saved.actualEndAtEpochS()).atZone(JST).getSecond());assertEquals(RegistrationMethod.MANUAL,repo.saved.startMethod());assertEquals(RegistrationMethod.MANUAL,repo.saved.endMethod());}
    @Test void correctionExplicitScheduleAllowsNull()throws Exception{old(false);complete(session(),"/attendance/42",1,DAY,2L,unchanged().schedule("",""),true);assertEquals(Attendance.Source.CORRECTION,repo.saved.scheduleSource());assertNull(repo.saved.scheduledStartTime());assertNull(repo.saved.scheduledEndTime());}
    @Test void deleteConfirmPreservesOriginalData()throws Exception{var a=old(false);var s=session();String t=prepare(s,"/attendance/42/delete",1,DAY,2L,null,true);mvc.perform(req(s,"/attendance/42/delete",1,DAY,2L,"SUBMIT",t,null)).andExpect(status().isConflict());assertEquals(0,repo.calls);confirm(s,"/attendance/42/delete",1,DAY,2L,t,null);var r=submit(s,"/attendance/42/delete",1,DAY,2L,t,null);assertEquals("/attendance?date="+DAY,r.getResponse().getHeader("Location"));assertTrue(repo.saved.isDeleted());assertEquals(a.actualStartAtEpochS(),repo.saved.actualStartAtEpochS());assertEquals(a.terminalId(),repo.saved.terminalId());}
    @Test void atdT61RestoreAdminAndOriginalId()throws Exception{old(true);mvc.perform(req(session(),"/attendance/42/restore",1,DAY,2L,"PREPARE",null,null)).andExpect(status().isForbidden());assertEquals(0,repo.calls);complete(admin(),"/attendance/42/restore",1,DAY,2L,null,true);assertEquals(42,repo.saved.id());assertFalse(repo.saved.isDeleted());}
    @Test void restoreBlockedWhenActiveExists()throws Exception{old(true);repo.rows.put(43L,repo.row(43,1,DAY,false));var r=mvc.perform(req(admin(),"/attendance/42/restore",1,DAY,2L,"PREPARE",null,null)).andExpect(status().isConflict()).andReturn();assertTrue(html(r).contains("ACTIVE_EXISTS"));assertEquals(0,repo.calls);}
    @Test void detailShowsJstSecondsQrAndMetrics()throws Exception{old(false);var r=mvc.perform(get("/attendance/42").session(session())).andExpect(status().isOk()).andReturn();String b=html(r);assertTrue(b.contains("09:00:37"));assertTrue(b.contains("14:00:40"));assertTrue(b.contains("QR"));assertTrue(b.contains("退所済み"));assertTrue(b.contains("利用時間"));}
    @Test void historyShowsBeforeAfterActorAndEscapes()throws Exception{old(false);var s=session();complete(s,"/attendance/42",1,DAY,2L,unchanged().note("<script>架空</script>"),true);var r=mvc.perform(get("/attendance/42/history").session(s)).andExpect(status().isOk()).andReturn();String b=html(r);assertTrue(b.contains("変更前"));assertTrue(b.contains("変更後"));assertTrue(b.contains("職員ID"));assertTrue(b.contains("旧備考"));assertTrue(b.contains("&lt;script&gt;"));assertFalse(b.contains("<script>"));}
    @Test void absentAndMissingMetricsDistinct()throws Exception{var s=session();complete(s,"/attendance",1,DAY,null,absent(),false);var r=mvc.perform(get("/attendance/101").session(s)).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("対象外"));repo.reset();complete(session(),"/attendance",1,DAY,null,remote(),false);r=mvc.perform(get("/attendance/101").session(session())).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("未確定"));assertTrue(html(r).contains("判定不能"));}
    @Test void atdT42T62OldVersionAndIdentityCompare()throws Exception{old(false);var s=session();var r=mvc.perform(req(s,"/attendance/42",1,DAY,1L,"PREPARE",null,unchanged().note("入力備考"))).andExpect(status().isConflict()).andReturn();assertTrue(html(r).contains("最新の保存値"));assertTrue(html(r).contains("入力備考"));assertTrue(html(r).contains("旧備考"));mvc.perform(req(s,"/attendance/42",2,DAY,2L,"PREPARE",null,unchanged())).andExpect(status().isConflict());mvc.perform(req(s,"/attendance/42",1,DAY.minusDays(1),2L,"PREPARE",null,unchanged())).andExpect(status().isConflict());assertEquals(0,repo.calls);}
    @Test void atdT62TokenMismatch409AndInvalid400()throws Exception{var s=session();String t=prepare(s,"/attendance",1,DAY,null,onsite(),false);mvc.perform(req(s,"/attendance",1,DAY,null,"SUBMIT",t,onsite().note("変更"))).andExpect(status().isConflict());mvc.perform(req(s,"/attendance",1,DAY,null,"SUBMIT","bad",onsite())).andExpect(status().isBadRequest());mvc.perform(req(session(),"/attendance",1,DAY,null,"SUBMIT",t,onsite())).andExpect(status().isBadRequest());assertEquals(0,repo.calls);}
    @Test void replayCommitsOnlyOnceAndPremisesChangeReconfirms()throws Exception{var s=session();String t=complete(s,"/attendance",1,DAY,null,onsite(),false);submit(s,"/attendance",1,DAY,null,t,onsite());assertEquals(1,repo.calls);repo.reset();s=session();t=prepare(s,"/attendance",1,DAY,null,onsite(),false);repo.base=List.of(new BaseSchedule(5,1,DAY,LocalTime.of(10,0),LocalTime.of(14,0),1,1,0,0));mvc.perform(req(s,"/attendance",1,DAY,null,"SUBMIT",t,onsite())).andExpect(status().isConflict());assertEquals(0,repo.writes);}
    @Test void atdT70AuthenticationAndTerminal()throws Exception{mvc.perform(get("/attendance")).andExpect(status().isUnauthorized());var term=UsernamePasswordAuthenticationToken.authenticated("synthetic-terminal",null,List.of(new SimpleGrantedAuthority("ROLE_TERMINAL")));mvc.perform(get("/attendance").with(authentication(term))).andExpect(status().isForbidden());mvc.perform(get("/attendance").session(session())).andExpect(status().isOk());mvc.perform(get("/attendance").session(admin())).andExpect(status().isOk());}
    @Test void atdT70ForcedPasswordAndAuthVersion()throws Exception{staff.forced=true;mvc.perform(get("/attendance").session(session())).andExpect(status().isForbidden());staff.forced=false;var s=session();staff.authVersion++;mvc.perform(get("/attendance").session(s)).andExpect(status().isUnauthorized());assertEquals(0,repo.calls);}
    @Test void atdT70CsrfRequired()throws Exception{var s=session();mvc.perform(post("/attendance").session(s).contentType(MediaType.APPLICATION_FORM_URLENCODED)).andExpect(status().isForbidden());mvc.perform(post("/attendance/42/delete").session(s).with(csrf().useInvalidToken())).andExpect(status().isForbidden());assertEquals(0,repo.calls);}
    @Test void atdT71RejectsUnexpectedParamsAndMethods()throws Exception{var s=session();mvc.perform(get("/attendance").session(s).param("userId","1 OR 1=1")).andExpect(status().isBadRequest());mvc.perform(req(s,"/attendance",1,DAY,null,"PREPARE",null,onsite()).param("staffId","9")).andExpect(status().isBadRequest());mvc.perform(req(s,"/attendance",1,DAY,null,"PREPARE",null,onsite()).param("userId","2")).andExpect(status().isBadRequest());mvc.perform(req(s,"/attendance",1,DAY,null,"PREPARE",null,onsite()).queryParam("x","1")).andExpect(status().isBadRequest());mvc.perform(delete("/attendance/42").session(s).with(csrf())).andExpect(status().isForbidden());mvc.perform(get("/attendance/42/delete").session(s)).andExpect(status().isForbidden());assertEquals(0,repo.calls);}
    @Test void atdT24StrictContactTimeAndFuture()throws Exception{var s=session();for(var d:List.of(absent().contact("OTHER"),onsite().contact("CONTACTED"),onsite().times("MINUTE","24:00","REMOVE",""),onsite().times("MINUTE","09:00:37","REMOVE",""),onsite().times("MINUTE","15:01","REMOVE",""))){mvc.perform(req(s,"/attendance",1,DAY,null,"PREPARE",null,d)).andExpect(status().isBadRequest());}mvc.perform(req(s,"/attendance",1,DAY.plusDays(1),null,"PREPARE",null,absent())).andExpect(status().isBadRequest());assertEquals(0,repo.calls);}
    @Test void atdT71EscapesNamesNotesAndConfirmation()throws Exception{repo.users.put(1L,new User(1,"<script>架空</script>",null,DAY.minusDays(40),null,UserStatus.ACTIVE,1,0,0));var s=session();var d=onsite().note("<img src=x onerror=alert(1)>");var r=mvc.perform(req(s,"/attendance",1,DAY,null,"PREPARE",null,d)).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("&lt;script&gt;"));assertTrue(html(r).contains("&lt;img"));assertFalse(html(r).contains("<img src=x"));submit(s,"/attendance",1,DAY,null,token(r),d);r=mvc.perform(get("/attendance").session(s)).andExpect(status().isOk()).andReturn();assertTrue(html(r).contains("&lt;script&gt;"));assertFalse(html(r).contains("<script>"));}
    @Test void atdT68UnknownClosesSessionWithoutToken()throws Exception{var s=session();String t=prepare(s,"/attendance",1,DAY,null,onsite(),false);repo.override=Status.COMMIT_UNKNOWN;var r=mvc.perform(req(s,"/attendance",1,DAY,null,"SUBMIT",t,onsite())).andExpect(status().isServiceUnavailable()).andReturn();assertTrue(s.isInvalid());assertTrue(html(r).contains("再操作せず"));assertFalse(html(r).contains(t));assertEquals(1,repo.calls);}
    @Test void rollbackDistinctFromUnknownNoRetry()throws Exception{var s=session();String t=prepare(s,"/attendance",1,DAY,null,onsite(),false);repo.override=Status.ROLLED_BACK;for(int i=0;i<2;i++){var r=mvc.perform(req(s,"/attendance",1,DAY,null,"SUBMIT",t,onsite())).andExpect(status().isServiceUnavailable()).andReturn();assertTrue(html(r).contains("取り消しが確定"));assertFalse(html(r).contains("保存結果が不明"));}assertFalse(s.isInvalid());assertEquals(1,repo.calls);assertEquals(0,repo.writes);}

    static final class Fake implements AttendanceRepository, AttendanceQueryRepository {
        final Map<Long,User> users=new LinkedHashMap<>();final Map<Long,Attendance> rows=new LinkedHashMap<>();final List<History> histories=new ArrayList<>();
        List<BaseSchedule> base;boolean noHistory;Status override;Attendance saved;int calls,writes;long next;
        void reset(){users.clear();users.put(1L,user(1,UserStatus.ACTIVE));users.put(2L,user(2,UserStatus.ACTIVE));rows.clear();histories.clear();base=List.of();noHistory=false;override=null;saved=null;calls=writes=0;next=101;queryCalls=0;queryFailure=false;afterQuery=()->{};}
        User user(long id,UserStatus s){return new User(id,"架空利用者"+id,null,DAY.minusDays(40),null,s,1,0,0);}
        List<UserStatusHistory> historyFor(User u){return noHistory?List.of():List.of(new UserStatusHistory(u.id(),u.id(),DAY.minusDays(40),u.status(),u.enrollmentStartDate(),u.enrollmentEndDate(),1,0));}
        Attendance row(long id,long uid,LocalDate date,boolean deleted){return new Attendance(id,uid,date,AttendanceType.ONSITE,LocalTime.of(9,0),LocalTime.of(15,0),Attendance.Source.BASE,date.atTime(9,0,37).atZone(JST).toEpochSecond(),date.atTime(14,0,40).atZone(JST).toEpochSecond(),null,RegistrationMethod.QR,RegistrationMethod.QR,"旧備考",null,null,7L,deleted,deleted?NOW.minusSeconds(120).toEpochMilli():null,deleted?1L:null,2,NOW.minusSeconds(240).toEpochMilli(),NOW.minusSeconds(60).toEpochMilli());}
        public Read read(StaffPrincipal a,Command c,Instant n){User u=users.get(c.userId());return u==null?new Read(Status.NOT_FOUND,null):new Read(Status.READY,new Snapshot(u,historyFor(u),base,List.of(),rows.values().stream().filter(x->x.userId()==c.userId()&&x.attendanceDate().equals(c.date())).toList()));}
        public RowRead detail(StaffPrincipal a,long id,Instant n){var row=rows.get(id);return new RowRead(row==null?Status.NOT_FOUND:Status.READY,row);}
        public HistoryRead history(StaffPrincipal a,long id,Instant n){var row=rows.get(id);return new HistoryRead(row==null?Status.NOT_FOUND:Status.READY,row,histories.stream().filter(h->h.attendanceId()==id).toList());}
        public ListRead list(StaffPrincipal a,ListCriteria c,Instant n){var all=rows.values().stream().filter(x->x.attendanceDate().equals(c.date())&&x.isDeleted()==c.deleted()&&(c.userId()==null||c.userId()==x.userId())).sorted(Comparator.comparingLong(Attendance::userId).thenComparingLong(Attendance::id)).map(x->new ListEntry(x,users.get(x.userId()))).toList();long max=all.isEmpty()?1:(all.size()-1)/20+1,page=Math.min(c.page(),max);int from=(int)((page-1)*20);return new ListRead(Status.READY,all.subList(from,Math.min(from+20,all.size())),all.size(),page);}
        // Read-only fixture: sorted candidates, no JDBC or production registration.
        int queryCalls; boolean queryFailure; Runnable afterQuery=()->{};
        public Status search(StaffPrincipal a,AttendanceQueryCondition q,LocalDate today,Instant n,java.util.function.Consumer<AttendanceQueryRepository.Candidate> sink){
            queryCalls++;if(queryFailure)return Status.UNAVAILABLE;
            var dates=new TreeSet<LocalDate>(Comparator.reverseOrder());
            if(q.singleDay())dates.add(q.criteria().startDate());else rows.values().stream().filter(x->!x.isDeleted()&&q.dateInScope(x.attendanceDate(),today)).forEach(x->dates.add(x.attendanceDate()));
            var ordered=users.values().stream().sorted(Comparator.comparing(User::nameKana,Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(User::id)).toList();
            for(var date:dates)for(var u:ordered){var records=rows.values().stream().filter(x->x.userId()==u.id()&&x.attendanceDate().equals(date)).toList();
                if(!q.singleDay()&&records.stream().noneMatch(x->!x.isDeleted()&&(q.mode()!=AttendanceQueryCondition.Mode.INCOMPLETE||x.attendanceType()!=AttendanceType.ABSENT&&x.actualEndAtEpochS()==null)))continue;
                sink.accept(new AttendanceQueryRepository.Candidate(u,date,historyFor(u),records,base.stream().filter(x->x.userId()==u.id()).toList(),List.of()));}
            afterQuery.run();return Status.READY;
        }
        public AttendanceQueryRepository.DashboardRead dashboard(StaffPrincipal a,LocalDate today,Instant n,java.util.function.Consumer<AttendanceQueryRepository.Candidate> sink){
            var status=search(a,AttendanceQueryCondition.day(today,1),today,n,sink);
            return new AttendanceQueryRepository.DashboardRead(status,status==Status.READY?rows.values().stream().filter(x->!x.isDeleted()&&x.attendanceDate().isBefore(today)&&x.attendanceType()!=AttendanceType.ABSENT&&x.actualEndAtEpochS()==null).count():null);
        }
        public WriteResult change(StaffPrincipal a,Command c,Instant n,String address,WriteGuard guard){calls++;var r=read(a,c,n);if(r.status()!=Status.READY)return WriteResult.of(r.status());var g=guard.recheck(r.snapshot(),NOW);if(g.status()!=Status.READY)return WriteResult.of(g.status());if(override!=null)return WriteResult.of(override);var plan=g.plan();saved=plan.after(c.targetId()==0?next++:c.targetId());if(plan.status()!=Status.UNCHANGED){var h=g.history(saved);histories.add(new History(histories.size()+1,h.attendanceId(),h.operation().name(),h.beforeJson(),h.afterJson(),h.staffId(),h.reason(),h.operatedAtEpochMs()));rows.put(saved.id(),saved);writes++;}return new WriteResult(plan.status(),saved);}
    }
    static final class WebClock extends Clock {
        Instant now=NOW; public Instant instant(){return now;}public ZoneId getZone(){return JST;}public Clock withZone(ZoneId zone){return Clock.fixed(now,zone);}
    }
    @TestConfiguration(proxyBeanMethods=false) static class Fixtures {
        @Bean Fixture attendanceAuthFixture(){return new Fixture();}
        @Bean @Primary WebClock attendanceWebClock(){return new WebClock();}
        @Bean Fake attendanceRepository(){var f=new Fake();f.reset();return f;}
        @Bean UserRepository attendanceUserRepository(Fake f){return new UserRepository(){
            public UserManagementResult.Listing search(StaffPrincipal a,SearchCriteria c,Instant n){var all=f.users.values().stream().filter(u->c.status()==null||u.status()==c.status()).toList();long max=all.isEmpty()?1:(all.size()-1)/20+1,page=Math.min(max,c.requestedPage());int from=(int)((page-1)*20);return new UserManagementResult.Listing(UserManagementResult.Status.SUCCESS,all.subList(from,Math.min(from+20,all.size())),all.size(),page);}
            public UserManagementResult.Detail detail(StaffPrincipal a,long id,Instant n){var u=f.users.get(id);return u==null?UserManagementResult.Detail.failure(UserManagementResult.Status.NOT_FOUND):new UserManagementResult.Detail(UserManagementResult.Status.SUCCESS,u,f.historyFor(u));}
            public UserRepository.Preview preview(StaffPrincipal a,UserRegistrationTokenStore.Binding b,Instant n){throw new UnsupportedOperationException();}
            public UserRepository.WriteResult change(StaffPrincipal a,UserRegistrationTokenStore.Binding b,Instant n,String address){throw new UnsupportedOperationException();}
        };}
    }
}
