package jp.jobridge.attendance.controller;

import java.time.*;
import java.util.*;
import jakarta.servlet.http.*;
import jp.jobridge.attendance.dto.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AttendanceQueryCondition.MetricFilter;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

/** Only explicit page navigation extends activity. Polling uses non-extending checks. */
@Controller
public final class DashboardController {
    static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final Set<String> NORMAL=Set.of("date","startDate","endDate","name","kana","userId","type","state","late","early","page","mode");
    private final AttendanceQueryService query;private final SessionService sessions;private final Clock clock;
    public DashboardController(AttendanceQueryService query,SessionService sessions,Clock clock){this.query=query;this.sessions=sessions;this.clock=clock;}
    @GetMapping("/dashboard") String dashboard(HttpServletRequest r,HttpServletResponse p,Model m){
        p.setHeader("Cache-Control","no-store");p.setHeader("Referrer-Policy","no-referrer");
        if(!r.getParameterMap().isEmpty()){p.setStatus(400);m.addAttribute("errorCode","INPUT_INVALID");return "dashboard/index";}
        var a=principal();var h=SessionValidationFilter.handle(r);
        if(a==null||sessions.validate(h,a,true)==null){SessionValidationFilter.close(r,sessions);p.setStatus(401);m.addAttribute("errorCode","DENIED");return "dashboard/index";}
        var d=query.getDashboard(h,a);
        if(d.status()!=Status.READY){if(d.status()==Status.DENIED)SessionValidationFilter.close(r,sessions);p.setStatus(http(d.status()));m.addAttribute("errorCode",d.status().name());return "dashboard/index";}
        var session=sessions.validate(h,a,false);
        if(session==null){SessionValidationFilter.close(r,sessions);p.setStatus(401);m.addAttribute("errorCode","DENIED");return "dashboard/index";}
        m.addAttribute("data",PollingResponse.dashboard(d,session,r.getContextPath()));
        m.addAttribute("rosters",rosters(h,a,d.referenceDate(),r.getContextPath()));return "dashboard/index";
    }
    /** Page-load only. Uses the same filters as the count cards, so the lists match the numbers. A roster failure never blanks the counts. */
    private java.util.List<DashboardRosterView> rosters(SessionService.Handle h,StaffPrincipal a,LocalDate date,String ctx){
        String base=ctx+"/attendance?date="+date;
        return java.util.List.of(
            DashboardRosterView.of("出席（通所・在宅）","通所と在宅の人です。",base,java.util.List.of(day(h,a,date,AttendanceType.ONSITE,null),day(h,a,date,AttendanceType.REMOTE,null))),
            DashboardRosterView.of("欠席","欠席として登録された人です。",base+"&type=ABSENT",java.util.List.of(day(h,a,date,AttendanceType.ABSENT,null))),
            DashboardRosterView.of("未確認（未連絡）","予定があるのに、出席も欠席も記録がない人です。",base+"&state=UNCONFIRMED",java.util.List.of(day(h,a,date,null,AttendanceState.UNCONFIRMED))));
    }
    private AttendanceSearchPage day(SessionService.Handle h,StaffPrincipal a,LocalDate date,AttendanceType type,AttendanceState state){
        return query.search(h,a,AttendanceQueryCondition.normal(new AttendanceSearchCriteria(date,date,null,null),null,type,state,MetricFilter.ANY,MetricFilter.ANY,1));
    }
    @GetMapping("/dashboard/data") ResponseEntity<PollingResponse> refresh(HttpServletRequest r){
        LocalDate date;try{exact(r,Set.of("date"));date=parseDate(r.getParameter("date"));}catch(RuntimeException e){return failure(Status.INPUT_INVALID);}
        var a=principal();var h=SessionValidationFilter.handle(r);
        if(a==null||sessions.validate(h,a,false)==null){SessionValidationFilter.close(r,sessions);return unauthorized();}
        if(!date.equals(today(clock)))return dateChanged();
        var d=query.getDashboard(h,a);if(d.status()!=Status.READY)return queryFailure(r,sessions,d.status());
        var session=sessions.validate(h,a,false);if(session==null){SessionValidationFilter.close(r,sessions);return unauthorized();}
        if(!date.equals(d.referenceDate())||!date.equals(today(clock)))return dateChanged();
        return ok(PollingResponse.dashboard(d,session,r.getContextPath()));
    }
    static StaffPrincipal principal(){var a=SecurityContextHolder.getContext().getAuthentication();return a!=null&&a.isAuthenticated()&&a.getPrincipal() instanceof StaffPrincipal p?p:null;}
    static ResponseEntity<PollingResponse> ok(PollingResponse v){return ResponseEntity.ok().header("Cache-Control","no-store").header("Referrer-Policy","no-referrer").body(v);}
    static ResponseEntity<PollingResponse> failure(Status s){return empty(http(s));}
    static ResponseEntity<PollingResponse> unauthorized(){return empty(401);}
    static ResponseEntity<PollingResponse> dateChanged(){return empty(409);}
    static ResponseEntity<PollingResponse> queryFailure(HttpServletRequest r,SessionService sessions,Status s){if(s==Status.DENIED)SessionValidationFilter.close(r,sessions);return failure(s);}
    private static ResponseEntity<PollingResponse> empty(int code){return ResponseEntity.status(code).header("Cache-Control","no-store").header("Referrer-Policy","no-referrer").build();}
    private static int http(Status s){return switch(s){case INPUT_INVALID->400;case DENIED->403;case UNAVAILABLE,CLOCK_INVALID->503;default->500;};}
    static AttendanceQueryCondition condition(HttpServletRequest r,Clock clock,boolean polling){
        exact(r,NORMAL);String mode=r.getParameter("mode"),date=r.getParameter("date"),from=r.getParameter("startDate"),to=r.getParameter("endDate");
        String raw=r.getParameter("page");long page=raw==null?1:positive(raw);String uid=r.getParameter("userId");Long id=uid==null||uid.isEmpty()?null:positive(uid);
        if("INCOMPLETE".equals(mode)){if(polling)throw invalid();exact(r,Set.of("mode","userId","page"));return AttendanceQueryCondition.incomplete(id,page);}
        if(mode!=null&&!mode.equals("NORMAL"))throw invalid();
        if(date!=null&&(from!=null||to!=null)||((from==null)!=(to==null)))throw invalid();
        if(date!=null)from=to=date;
        if(from==null){if(polling)throw invalid();from=to=today(clock).toString();}
        LocalDate start=parseDate(from),end=parseDate(to);if(polling&&!start.equals(end))throw invalid();
        var criteria=new AttendanceSearchCriteria(start,end,r.getParameter("name"),r.getParameter("kana"));
        var q=AttendanceQueryCondition.normal(criteria,id,optional(AttendanceType.class,r.getParameter("type")),optional(AttendanceState.class,r.getParameter("state")),metric(r.getParameter("late")),metric(r.getParameter("early")),page);
        q.validateReference(today(clock));return q;
    }
    private static LocalDate today(Clock c){return LocalDate.ofInstant(c.instant(),JST);}
    private static void exact(HttpServletRequest r,Set<String> keys){for(var e:r.getParameterMap().entrySet())if(!keys.contains(e.getKey())||e.getValue()==null||e.getValue().length!=1)throw invalid();}
    private static LocalDate parseDate(String s){if(s==null||!s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw invalid();var d=LocalDate.parse(s);if(d.getYear()<1000)throw invalid();return d;}
    private static long positive(String s){if(s==null||!s.matches("[0-9]{1,19}"))throw invalid();long n=Long.parseLong(s);if(n<=0)throw invalid();return n;}
    private static <E extends Enum<E>> E optional(Class<E> c,String s){return s==null||s.isEmpty()?null:Enum.valueOf(c,s);}
    private static MetricFilter metric(String s){var f=optional(MetricFilter.class,s);return f==null?MetricFilter.ANY:f;}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("INVALID_QUERY_WEB_INPUT");}
}
