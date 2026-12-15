package jp.jobridge.attendance.controller;

import java.time.*;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jp.jobridge.attendance.dto.ScheduleManagementResult.*;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.ScheduleChangePolicy.*;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

/** Six approved method/path pairs only. No DB or token ownership at Web boundary. */
@Controller
public final class ScheduleController {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final Set<String> GET_BASE=Set.of("userId","date","editId","copy");
    private static final Set<String> GET_DAILY=Set.of("userId","date","month","editId","copy");
    private static final Set<String> POST=Set.of("userId","date","start","end","copyMode","version","step","token","_csrf");
    private final ScheduleService schedules;
    private final SessionService sessions;
    private final Clock clock;
    private final ScheduleInputPolicy input=new ScheduleInputPolicy();
    public ScheduleController(ScheduleService schedules,SessionService sessions,Clock clock){this.schedules=schedules;this.sessions=sessions;this.clock=clock;}
    @GetMapping("/schedules") String base(HttpServletRequest r,HttpServletResponse p,Model m){return display(Kind.BASE,r,p,m);}
    @GetMapping("/schedules/daily") String daily(HttpServletRequest r,HttpServletResponse p,Model m){return display(Kind.DAILY,r,p,m);}
    @PostMapping("/schedules") String createBase(HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Kind.BASE,null,r,p,m);}
    @PostMapping("/schedules/{id:[0-9]+}") String updateBase(@PathVariable("id") String id,HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Kind.BASE,id,r,p,m);}
    @PostMapping("/schedules/daily") String createDaily(HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Kind.DAILY,null,r,p,m);}
    @PostMapping("/schedules/daily/{id:[0-9]+}") String updateDaily(@PathVariable("id") String id,HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Kind.DAILY,id,r,p,m);}

    private String display(Kind k,HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);final long uid,id;final LocalDate date;final YearMonth month;final boolean copy;
        try{
            exact(r,k==Kind.BASE?GET_BASE:GET_DAILY);uid=positive(r.getParameter("userId"));
            id=r.getParameter("editId")==null?0:positive(r.getParameter("editId"));
            String raw=r.getParameter("date"),mo=r.getParameter("month"),cp=r.getParameter("copy");
            if(cp!=null&&!cp.equals("1"))throw invalid();copy=cp!=null;
            LocalDate now=today();
            YearMonth requested=mo==null?null:month(mo);
            date=raw!=null?date(raw):requested!=null&&!requested.equals(YearMonth.from(now))?requested.atDay(1):now;
            month=YearMonth.from(date);if(requested!=null&&!month.equals(requested))throw invalid();
        }catch(RuntimeException e){return error(p,m,Status.INVALID_INPUT);}
        StaffPrincipal a=active(r);if(a==null)return authError(p,m);
        var h=SessionValidationFilter.handle(r);User user;LocalDate now=today();Times times=new Times(null,null);long version=0;
        if(k==Kind.BASE){
            BaseView v=schedules.getBaseView(h,a,uid);if(v.status()!=Status.READY)return resultError(r,p,m,v.status());
            user=v.user();now=v.today();m.addAttribute("baseView",v);m.addAttribute("currentRows",v.currentRow()==null?List.of():List.of(v.currentRow()));
            List<BaseSchedule> rows=new ArrayList<>(v.past());if(v.currentRow()!=null)rows.add(v.currentRow());rows.addAll(v.future());
            if(id!=0){var row=rows.stream().filter(b->b.id()==id).findFirst().orElse(null);if(row==null)return error(p,m,Status.NOT_FOUND);if(!row.effectiveFromDate().equals(date))return error(p,m,Status.CONFLICT);times=new Times(row.startTime(),row.endTime());version=row.version();}
        }else{
            DailyView v=schedules.getDailyView(h,a,uid,month,date);if(v.status()!=Status.READY)return resultError(r,p,m,v.status());user=v.user();m.addAttribute("dailyView",v);
            if(id!=0){var row=v.rows().stream().filter(d->d.id()==id).findFirst().orElse(null);if(row==null)return error(p,m,Status.NOT_FOUND);if(!row.scheduleDate().equals(date))return error(p,m,Status.CONFLICT);times=new Times(row.startTime(),row.endTime());version=row.version();}
        }
        boolean editable=canEdit(user,date,now);CopyMode mode=CopyMode.NONE;
        if(copy){if(id==0)return error(p,m,Status.COPY_UNAVAILABLE);if(!editable)return error(p,m,Status.READ_ONLY);var c=schedules.copyTimes(h,a,uid,k,date);if(c.status()!=Status.READY)return resultError(r,p,m,c.status());times=c.times();mode=k==Kind.BASE?CopyMode.PREVIOUS_BASE:CopyMode.EFFECTIVE_BASE;}
        common(m,k,new Command(k,uid,id,version,date,times,mode));m.addAttribute("user",user);m.addAttribute("today",now);m.addAttribute("editable",editable);m.addAttribute("copyAllowed",editable&&id!=0&&(k==Kind.DAILY||date.isAfter(now)));m.addAttribute("month",month);
        return k==Kind.BASE?"schedules/base":"schedules/daily";
    }
    private String mutate(Kind kind,String rawId,HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);final Command c;final String step,token;
        try{
            if(r.getQueryString()!=null||r.getContentType()==null||!MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(MediaType.parseMediaType(r.getContentType())))throw invalid();
            exact(r,POST);long id=rawId==null?0:positive(rawId);String ver=r.getParameter("version");long version=id==0?0:positive(ver);
            if(id==0&&ver!=null)throw invalid();
            c=new Command(kind,positive(r.getParameter("userId")),id,version,date(r.getParameter("date")),new Times(input.parseTime(required(r,"start")),input.parseTime(required(r,"end"))),CopyMode.valueOf(required(r,"copyMode")));
            if(c.copyMode()==CopyMode.PREVIOUS_BASE&&kind!=Kind.BASE||c.copyMode()==CopyMode.EFFECTIVE_BASE&&kind!=Kind.DAILY)throw invalid();
            step=required(r,"step");token=r.getParameter("token");
            if(!Set.of("PREPARE","CONFIRM","SUBMIT").contains(step)||("PREPARE".equals(step)&&token!=null))throw invalid();
        }catch(RuntimeException e){return error(p,m,Status.INVALID_INPUT);}
        StaffPrincipal a=active(r);if(a==null)return authError(p,m);var h=SessionValidationFilter.handle(r);
        if(!step.equals("PREPARE")&&(token==null||!token.matches("[A-Za-z0-9_-]{43}")))return error(p,m,Status.TOKEN_REJECTED);
        if(step.equals("PREPARE")){
            Preview v=schedules.prepare(h,a,c);if(v.status()!=Status.READY&&v.status()!=Status.CONFIRMATION_REQUIRED)return resultError(r,p,m,v.status());
            common(m,kind,c);m.addAttribute("preview",v);m.addAttribute("token",v.token());m.addAttribute("nextStep",v.status()==Status.CONFIRMATION_REQUIRED?"CONFIRM":"SUBMIT");return "schedules/confirm";
        }
        Mutation v=step.equals("CONFIRM")?schedules.confirm(h,a,token,c):schedules.submit(h,a,token,c,r.getRemoteAddr());
        if(v.status()==Status.CONFIRMED){common(m,kind,c);m.addAttribute("token",token);m.addAttribute("nextStep","SUBMIT");return "schedules/confirm";}
        if(Set.of(Status.CREATED,Status.UPDATED,Status.UNCHANGED,Status.ALREADY_COMPLETED).contains(v.status())){
            p.setStatus(303);p.setHeader("Location",r.getContextPath()+path(kind)+"?userId="+c.userId()+"&date="+c.date());return null;
        }
        return resultError(r,p,m,v.status());
    }
    private static boolean canEdit(User u,LocalDate d,LocalDate today){return (u.status()==UserStatus.ACTIVE||u.status()==UserStatus.SUSPENDED)&&!d.isBefore(today)&&!d.isBefore(u.enrollmentStartDate())&&(u.enrollmentEndDate()==null||!d.isAfter(u.enrollmentEndDate()));}
    private static String path(Kind k){return k==Kind.BASE?"/schedules":"/schedules/daily";}
    private static void common(Model m,Kind k,Command c){m.addAttribute("command",c);m.addAttribute("listPath",path(k));m.addAttribute("actionPath",path(k)+(c.targetId()==0?"":"/"+c.targetId()));m.addAttribute("copyLabel",switch(c.copyMode()){case NONE->"手入力";case PREVIOUS_BASE->"直前の基本予定";case EFFECTIVE_BASE->"対象日の基本予定";});m.addAttribute("startText",c.times().start()==null?"":c.times().start().toString());m.addAttribute("endText",c.times().end()==null?"":c.times().end().toString());}
    private LocalDate today(){return LocalDate.ofInstant(clock.instant(),JST);}
    private StaffPrincipal active(HttpServletRequest r){var auth=SecurityContextHolder.getContext().getAuthentication();StaffPrincipal a=auth!=null&&auth.isAuthenticated()&&auth.getPrincipal() instanceof StaffPrincipal x?x:null;if(a==null||sessions.validate(SessionValidationFilter.handle(r),a,true)==null){SessionValidationFilter.close(r,sessions);return null;}return a;}
    private String resultError(HttpServletRequest r,HttpServletResponse p,Model m,Status s){if(s==Status.COMMIT_UNKNOWN||s==Status.COMMITTED_UNSAFE||s==Status.DENIED||s==Status.CLOCK_REGRESSION){SessionValidationFilter.close(r,sessions);}return error(p,m,s);}
    private static String authError(HttpServletResponse p,Model m){error(p,m,Status.DENIED);p.setStatus(401);return "schedules/confirm";}
    private static String error(HttpServletResponse p,Model m,Status s){headers(p);p.setStatus(switch(s){case INVALID_INPUT,PAST_DATE->400;case NOT_FOUND->404;case DENIED->403;case CONFLICT,OUTSIDE_ENROLLMENT,READ_ONLY,TOKEN_REJECTED,RECONFIRM_REQUIRED,CONFIRMATION_REQUIRED,PROCESSING,COPY_UNAVAILABLE->409;case CAPACITY,UNAVAILABLE,NOT_STARTED,ROLLED_BACK,COMMIT_UNKNOWN,COMMITTED_UNSAFE,CLOCK_REGRESSION,INCONSISTENT_STATE,VERSION_OVERFLOW->503;default->500;});m.addAttribute("errorCode",s.name());m.addAttribute("uncertain",s==Status.COMMIT_UNKNOWN||s==Status.COMMITTED_UNSAFE);return "schedules/confirm";}
    private static void headers(HttpServletResponse p){p.setHeader("Cache-Control","no-store");p.setHeader("Referrer-Policy","no-referrer");}
    private static String required(HttpServletRequest r,String k){String v=r.getParameter(k);if(v==null)throw invalid();return v;}
    private static void exact(HttpServletRequest r,Set<String> allowed){for(var e:r.getParameterMap().entrySet())if(!allowed.contains(e.getKey())||e.getValue()==null||e.getValue().length!=1)throw invalid();}
    private static long positive(String v){if(v==null||!v.matches("[0-9]{1,19}"))throw invalid();long n=Long.parseLong(v);if(n<=0)throw invalid();return n;}
    private static LocalDate date(String v){if(v==null||!v.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw invalid();var d=LocalDate.parse(v);if(d.getYear()<1000)throw invalid();return d;}
    private static YearMonth month(String v){if(v==null||!v.matches("[0-9]{4}-[0-9]{2}"))throw invalid();var d=YearMonth.parse(v);if(d.getYear()<1000)throw invalid();return d;}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("INVALID_SCHEDULE_WEB_INPUT");}
}
