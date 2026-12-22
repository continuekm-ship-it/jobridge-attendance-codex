package jp.jobridge.attendance.controller;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jp.jobridge.attendance.dto.AttendanceManagementResult;
import jp.jobridge.attendance.dto.AttendanceManagementResult.*;
import jp.jobridge.attendance.dto.UserManagementResult;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.*;
import jp.jobridge.attendance.service.AttendanceChangePolicy.*;
import jp.jobridge.attendance.service.AttendanceInputPolicy.*;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import jp.jobridge.attendance.dto.PollingResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

/** HTTP adapter only; no persistence or independent confirmation authority. */
@Controller
public final class AttendanceController {
    private static final ZoneId JST=ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter SECOND=DateTimeFormatter.ofPattern("HH:mm:ss").withZone(JST), MINUTE=DateTimeFormatter.ofPattern("HH:mm").withZone(JST), STAMP=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(JST);
    private static final Set<String> LIST=Set.of("date","userId","page"), SELECT=Set.of("date","userId","q","page");
    private static final Set<String> CREATE=Set.of("userId","date","type","startMode","start","endMode","end","contact","note","reason","step","token","_csrf");
    private static final Set<String> CORRECT=Set.of("userId","date","version","type","startMode","start","endMode","end","contact","note","reason","correctSchedule","plannedStart","plannedEnd","step","token","_csrf");
    private static final Set<String> ACTION=Set.of("userId","date","version","reason","step","token","_csrf");
    private final AttendanceService attendance;private final UserService users;private final SessionService sessions;private final Clock clock;private final AttendanceQueryService query;
    public AttendanceController(AttendanceService attendance,UserService users,SessionService sessions,Clock clock,AttendanceQueryService query){this.attendance=attendance;this.users=users;this.sessions=sessions;this.clock=clock;this.query=query;}
    @GetMapping("/attendance") String list(HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p); AttendanceQueryCondition condition;
        try{condition=DashboardController.condition(r,clock,false);}catch(RuntimeException e){return error(p,m,Status.INPUT_INVALID);}
        var a=active(r);if(a==null)return authError(p,m);
        var result=query.search(SessionValidationFilter.handle(r),a,condition);
        if(result.status()!=Status.READY)return resultError(r,p,m,result.status());
        var session=sessions.validate(SessionValidationFilter.handle(r),a,false);
        if(session==null){SessionValidationFilter.close(r,sessions);return authError(p,m);}
        var view=PollingResponse.attendance(result,session,attendance.available(),attendance.available()&&users.available()&&AttendanceChangePolicy.allowed(a,Permission.REGISTER_ATTENDANCE),r.getContextPath());
        m.addAttribute("data",view);m.addAttribute("filterLabel",filterLabel(r));m.addAttribute("condition",condition);m.addAttribute("date",condition.singleDay()?condition.criteria().startDate().toString():result.referenceDate().toString());
        m.addAttribute("userId",condition.userId());m.addAttribute("canRestore",attendance.available()&&AttendanceChangePolicy.allowed(a,Permission.RESTORE_ATTENDANCE));
        m.addAttribute("canRegister",view.canRegister());pages(m,result.total(),result.page());
        m.addAttribute("pollToday",condition.singleDay()&&condition.criteria().startDate().equals(result.referenceDate()));
        String ctx=r.getContextPath();long max=result.total()==0?1:(result.total()-1)/20+1;
        m.addAttribute("pageUrl",PollingResponse.url(ctx,condition,result.page()));
        m.addAttribute("prevUrl",result.page()>1?PollingResponse.url(ctx,condition,result.page()-1):null);
        m.addAttribute("nextUrl",result.page()<max?PollingResponse.url(ctx,condition,result.page()+1):null);
        return "attendance/list";
    }
    @GetMapping("/attendance/data") ResponseEntity<PollingResponse> refresh(HttpServletRequest r){
        AttendanceQueryCondition condition;
        try{condition=DashboardController.condition(r,clock,true);}catch(RuntimeException e){return DashboardController.failure(Status.INPUT_INVALID);}
        var a=DashboardController.principal();var h=SessionValidationFilter.handle(r);
        if(a==null||sessions.validate(h,a,false)==null){SessionValidationFilter.close(r,sessions);return DashboardController.unauthorized();}
        var day=condition.criteria().startDate();
        if(!day.equals(LocalDate.ofInstant(clock.instant(),JST)))return DashboardController.dateChanged();
        var result=query.search(h,a,condition);
        if(result.status()!=Status.READY)return DashboardController.queryFailure(r,sessions,result.status());
        var session=sessions.validate(h,a,false);
        if(session==null){SessionValidationFilter.close(r,sessions);return DashboardController.unauthorized();}
        if(!day.equals(result.referenceDate())||!day.equals(LocalDate.ofInstant(clock.instant(),JST)))return DashboardController.dateChanged();
        return DashboardController.ok(PollingResponse.attendance(result,session,attendance.available(),attendance.available()&&users.available()&&AttendanceChangePolicy.allowed(a,Permission.REGISTER_ATTENDANCE),r.getContextPath()));
    }
    @GetMapping("/attendance/deleted") String deleted(HttpServletRequest r,HttpServletResponse p,Model m){return listing(true,r,p,m);}
    @GetMapping("/attendance/new") String newForm(HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);LocalDate date;Long uid;long page;String q;
        try{exact(r,SELECT);date=requestDate(r);uid=optionalId(r.getParameter("userId"));page=page(r);q=r.getParameter("q");}catch(RuntimeException e){return error(p,m,Status.INPUT_INVALID);}
        var a=active(r);if(a==null)return authError(p,m);var h=SessionValidationFilter.handle(r);
        if(!users.available())return error(p,m,Status.UNAVAILABLE);
        var listing=users.search(h,a,q,null,page);if(listing.status()!=UserManagementResult.Status.SUCCESS)return error(p,m,userFailure(listing.status()));
        User selected=null;
        if(uid!=null){var d=users.getDetail(h,a,uid);if(d.status()!=UserManagementResult.Status.SUCCESS)return error(p,m,userFailure(d.status()));selected=d.user();}
        m.addAttribute("userChoices",listing.users());m.addAttribute("selectedUser",selected);m.addAttribute("selectionDate",date.toString());m.addAttribute("query",q==null?"":q);m.addAttribute("selectionUserId",uid);
        pages(m,listing.total(),listing.page());
        if(selected!=null){var c=new Command(Operation.CREATE,selected.id(),date,0,0,new Input(AttendanceType.ONSITE,new TimeEdit(EditMode.MINUTE,""),new TimeEdit(EditMode.REMOVE,null),null,null,false,null,null),null);form(m,c,null);}
        return "attendance/form";
    }
    @GetMapping("/attendance/{id:[0-9]+}/edit") String edit(@PathVariable("id") String raw,HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);long id;try{exact(r,Set.of());id=positive(raw);}catch(RuntimeException e){return error(p,m,Status.INPUT_INVALID);}
        var a=active(r);if(a==null)return authError(p,m);var h=SessionValidationFilter.handle(r);var d=attendance.getDetail(h,a,id);if(d.status()!=Status.READY)return resultError(r,p,m,d.status());
        var row=d.row();if(row.isDeleted())return error(p,m,Status.INVALID_STATE);
        var c=new Command(Operation.CORRECT,row.userId(),row.attendanceDate(),row.id(),row.version(),new Input(row.attendanceType(),existingEdit(row.actualStartAtEpochS()),existingEdit(row.actualEndAtEpochS()),row.contactStatus(),row.note(),false,null,null),null);
        form(m,c,row);return "attendance/form";
    }
    @GetMapping("/attendance/{id:[0-9]+}") String detail(@PathVariable("id") String raw,HttpServletRequest r,HttpServletResponse p,Model m){return detailPage(raw,false,r,p,m);}
    @GetMapping("/attendance/{id:[0-9]+}/history") String history(@PathVariable("id") String raw,HttpServletRequest r,HttpServletResponse p,Model m){return detailPage(raw,true,r,p,m);}
    @PostMapping("/attendance") String create(HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Operation.CREATE,null,r,p,m);}
    @PostMapping("/attendance/{id:[0-9]+}") String correct(@PathVariable("id") String id,HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Operation.CORRECT,id,r,p,m);}
    @PostMapping("/attendance/{id:[0-9]+}/delete") String delete(@PathVariable("id") String id,HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Operation.DELETE,id,r,p,m);}
    @PostMapping("/attendance/{id:[0-9]+}/restore") String restore(@PathVariable("id") String id,HttpServletRequest r,HttpServletResponse p,Model m){return mutate(Operation.RESTORE,id,r,p,m);}

    private String listing(boolean deleted,HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);LocalDate date;Long uid;long page;
        try{exact(r,LIST);date=requestDate(r);uid=optionalId(r.getParameter("userId"));page=page(r);}catch(RuntimeException e){return error(p,m,Status.INPUT_INVALID);}
        var a=active(r);if(a==null)return authError(p,m);var l=attendance.list(SessionValidationFilter.handle(r),a,date,deleted,uid,page);if(l.status()!=Status.READY)return resultError(r,p,m,l.status());
        m.addAttribute("rows",l.rows().stream().map(x->new ListView(x.row(),x.userName(),display(x.row(),x.state(),x.metrics()),minuteActual(x.row().actualStartAtEpochS()),minuteActual(x.row().actualEndAtEpochS()))).toList());m.addAttribute("date",date.toString());m.addAttribute("userId",uid);m.addAttribute("canRestore",AttendanceChangePolicy.allowed(a,Permission.RESTORE_ATTENDANCE));m.addAttribute("canRegister",users.available()&&AttendanceChangePolicy.allowed(a,Permission.REGISTER_ATTENDANCE));pages(m,l.total(),l.page());return deleted?"attendance/deleted":"attendance/list";
    }
    private String detailPage(String raw,boolean history,HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);long id;try{exact(r,Set.of());id=positive(raw);}catch(RuntimeException e){return error(p,m,Status.INPUT_INVALID);}
        var a=active(r);if(a==null)return authError(p,m);var h=SessionValidationFilter.handle(r);var d=attendance.getDetail(h,a,id);if(d.status()!=Status.READY)return resultError(r,p,m,d.status());
        var row=d.row();m.addAttribute("row",row);m.addAttribute("createdAt",stamp(row.createdAtEpochMs()));m.addAttribute("updatedAt",stamp(row.updatedAtEpochMs()));m.addAttribute("display",display(row,d.state(),d.metrics()));m.addAttribute("canEdit",!row.isDeleted()&&AttendanceChangePolicy.allowed(a,Permission.EDIT_ATTENDANCE));m.addAttribute("canDelete",!row.isDeleted()&&AttendanceChangePolicy.allowed(a,Permission.DELETE_ATTENDANCE));m.addAttribute("canRestore",row.isDeleted()&&AttendanceChangePolicy.allowed(a,Permission.RESTORE_ATTENDANCE));m.addAttribute("canHistory",AttendanceChangePolicy.allowed(a,Permission.VIEW_ATTENDANCE_HISTORY));
        if(history){var hv=attendance.getHistory(h,a,id);if(hv.status()!=Status.READY)return resultError(r,p,m,hv.status());m.addAttribute("histories",hv.rows().stream().map(x->new HistoryLine(x,stamp(x.operatedAtEpochMs()))).toList());}
        return "attendance/detail";
    }
    private String mutate(Operation op,String raw,HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p);Command c;String step,token;
        try{
            if(r.getQueryString()!=null||r.getContentType()==null||!MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(MediaType.parseMediaType(r.getContentType())))throw invalid();
            exact(r,op==Operation.CREATE?CREATE:op==Operation.CORRECT?CORRECT:ACTION);
            long id=op==Operation.CREATE?0:positive(raw),version=id==0?0:positive(required(r,"version"));
            long uid=positive(required(r,"userId"));LocalDate date=date(required(r,"date"));Input input=null;
            if(op==Operation.CREATE||op==Operation.CORRECT){
                AttendanceType type=AttendanceType.valueOf(required(r,"type"));var start=timeEdit(r,"start");var end=timeEdit(r,"end");
                String contact=nullable(required(r,"contact")),note=nullable(required(r,"note"));
                var validator=new AttendanceInputPolicy();validator.validateContact(type,contact);validator.validateText(note);
                boolean cs=false;LocalTime ps=null,pe=null;
                if(op==Operation.CORRECT){String flag=r.getParameter("correctSchedule");if(flag!=null&&!flag.equals("true")&&!flag.equals("false"))throw invalid();cs="true".equals(flag);var policy=new ScheduleInputPolicy();ps=policy.parseTime(required(r,"plannedStart"));pe=policy.parseTime(required(r,"plannedEnd"));if(!cs&&(ps!=null||pe!=null))throw invalid();}
                input=new Input(type,start,end,contact,note,cs,ps,pe);
            }
            String reason=nullable(required(r,"reason"));new AttendanceInputPolicy().validateText(reason);c=new Command(op,uid,date,id,version,input,reason);step=required(r,"step");token=r.getParameter("token");
            if(!Set.of("PREPARE","CONFIRM","SUBMIT").contains(step)||step.equals("PREPARE")&&token!=null)throw invalid();
        }catch(RuntimeException e){return error(p,m,Status.INPUT_INVALID);}
        var a=active(r);if(a==null)return authError(p,m);var h=SessionValidationFilter.handle(r);
        if(!AttendanceChangePolicy.allowed(a,AttendanceChangePolicy.permission(op)))return error(p,m,Status.DENIED);
        if(!step.equals("PREPARE")&&(token==null||!token.matches("[A-Za-z0-9_-]{43}")))return error(p,m,Status.TOKEN_REJECTED);
        if(step.equals("PREPARE")){
            if(op==Operation.CREATE){if(!users.available())return error(p,m,Status.UNAVAILABLE);var selected=users.getDetail(h,a,c.userId());if(selected.status()!=UserManagementResult.Status.SUCCESS)return error(p,m,userFailure(selected.status()));m.addAttribute("userName",selected.user().name());}
            else {var latest=attendance.getDetail(h,a,c.targetId());if(latest.status()!=Status.READY)return resultError(r,p,m,latest.status());if(latest.row().userId()!=c.userId()||!latest.row().attendanceDate().equals(c.date())||latest.row().version()!=c.expectedVersion())return conflict(r,p,m,Status.VERSION_CONFLICT,c,a);}
            var v=attendance.prepare(h,a,c);if(v.status()!=Status.READY&&v.status()!=Status.CONFIRMATION_REQUIRED)return conflict(r,p,m,v.status(),c,a);
            confirmation(m,c,v.token(),v.status()==Status.CONFIRMATION_REQUIRED?"CONFIRM":"SUBMIT");m.addAttribute("preview",v);m.addAttribute("before",v.data().before()==null?null:display(v.data().before(),null,null));m.addAttribute("proposed",proposed(v.data().proposed()));m.addAttribute("warningLabels",v.warnings().stream().sorted().map(AttendanceController::warning).toList());return "attendance/confirm";
        }
        if(op==Operation.CREATE&&!users.available())return error(p,m,Status.UNAVAILABLE);
        Mutation v=step.equals("CONFIRM")?attendance.confirm(h,a,token,c):attendance.submit(h,a,token,c,r.getRemoteAddr());
        if(v.status()==Status.CONFIRMED){confirmation(m,c,token,"SUBMIT");return "attendance/confirm";}
        if(AttendanceManagementResult.successful(v.status())){p.setStatus(303);p.setHeader("Location",r.getContextPath()+(v.status()==Status.DELETED?"/attendance?date="+c.date():"/attendance/"+v.attendanceId()));return null;}
        return conflict(r,p,m,v.status(),c,a);
    }
    private String conflict(HttpServletRequest r,HttpServletResponse p,Model m,Status s,Command c,StaffPrincipal a){
        if(Set.of(Status.VERSION_CONFLICT,Status.ACTIVE_EXISTS,Status.RECONFIRM_REQUIRED,Status.TOKEN_MISMATCH,Status.INVALID_STATE).contains(s)){
            m.addAttribute("submitted",submitted(c));m.addAttribute("submittedVersion",c.expectedVersion());var h=SessionValidationFilter.handle(r);
            if(c.targetId()!=0){var latest=attendance.getDetail(h,a,c.targetId());if(latest.status()==Status.READY){m.addAttribute("latest",display(latest.row(),latest.state(),latest.metrics()));m.addAttribute("latestRow",latest.row());}else if(latest.status()==Status.DENIED)return resultError(r,p,m,Status.DENIED);else m.addAttribute("latestUnavailable",true);}
            else{var l=attendance.list(h,a,c.date(),false,c.userId(),1);if(l.status()==Status.READY&&!l.rows().isEmpty()){var x=l.rows().getFirst();m.addAttribute("latest",display(x.row(),x.state(),x.metrics()));m.addAttribute("latestRow",x.row());}else if(l.status()==Status.READY)m.addAttribute("latestEmpty",true);else if(l.status()==Status.DENIED)return resultError(r,p,m,Status.DENIED);else m.addAttribute("latestUnavailable",true);}
        }
        return resultError(r,p,m,s);
    }
    private static String submitted(Command c){var i=c.input();return operation(c.operation())+" 利用者ID="+c.userId()+" 対象日="+c.date()+" version="+c.expectedVersion()+(i==null?"":" 形態="+type(i.type())+" 開始="+editText(i.start())+" 終了="+editText(i.end())+" 連絡="+(i.type()==AttendanceType.ABSENT?contact(i.contact()):"対象外")+" 備考="+text(i.note())+" 予定訂正="+(i.correctSchedule()?text(i.plannedStart())+" ～ "+text(i.plannedEnd()):"なし"))+" 理由="+text(c.reason());}
    private static String editText(TimeEdit e){return switch(e.mode()){case KEEP->"変更なし";case REMOVE->"なし";case MINUTE,SECOND->e.value();};}
    private static TimeEdit existingEdit(Long epoch){return epoch==null?new TimeEdit(EditMode.REMOVE,null):new TimeEdit(EditMode.MINUTE,MINUTE.format(Instant.ofEpochSecond(epoch)));}
    private static TimeEdit timeEdit(HttpServletRequest r,String key){EditMode mode=EditMode.valueOf(required(r,key+"Mode"));String value=required(r,key);if(mode==EditMode.KEEP||mode==EditMode.REMOVE){if(!value.isEmpty())throw invalid();return new TimeEdit(mode,null);}if(mode==EditMode.MINUTE?!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]"):!value.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]"))throw invalid();return new TimeEdit(mode,value);}
    private static void form(Model m,Command c,Attendance row){common(m,c);m.addAttribute("row",row);m.addAttribute("oldDisplay",row==null?null:display(row,null,null));}
    private static void confirmation(Model m,Command c,String token,String next){common(m,c);m.addAttribute("token",token);m.addAttribute("nextStep",next);m.addAttribute("submitted",submitted(c));}
    private static void common(Model m,Command c){m.addAttribute("command",c);m.addAttribute("dateText",c.date().toString());m.addAttribute("operationText",operation(c.operation()));m.addAttribute("actionPath",switch(c.operation()){case CREATE->"/attendance";case CORRECT->"/attendance/"+c.targetId();case DELETE->"/attendance/"+c.targetId()+"/delete";case RESTORE->"/attendance/"+c.targetId()+"/restore";});m.addAttribute("editing",c.operation()==Operation.CORRECT);var i=c.input();if(i!=null){m.addAttribute("startText",text(i.start().value()));m.addAttribute("endText",text(i.end().value()));m.addAttribute("plannedStartText",text(i.plannedStart()));m.addAttribute("plannedEndText",text(i.plannedEnd()));}}
    private static void pages(Model m,long total,long page){long max=total==0?1:(total-1)/20+1;m.addAttribute("total",total);m.addAttribute("page",page);m.addAttribute("maxPage",max);m.addAttribute("previous",page>1?page-1:null);m.addAttribute("next",page<max?page+1:null);}
    public record ListView(Attendance row,String userName,Display display,String startMinute,String endMinute){}
    public record HistoryLine(History row,String operated){}
    public record Display(String type,String state,String plannedStart,String plannedEnd,String source,String start,String end,String startMethod,String endMethod,String contact,String note,String late,String early,String usage,String deletedAt){}
    private static Display display(Attendance r,AttendanceState state,AttendanceMetrics metrics){return new Display(type(r.attendanceType()),state==null?"":state(state),time(r.scheduledStartTime()),time(r.scheduledEndTime()),r.scheduleSource().name(),actual(r.actualStartAtEpochS()),actual(r.actualEndAtEpochS()),method(r.startMethod()),method(r.endMethod()),r.attendanceType()==AttendanceType.ABSENT?contact(r.contactStatus()):"対象外",text(r.note()),metrics==null?"":metric(metrics.lateMinutes(),false),metrics==null?"":metric(metrics.earlyMinutes(),false),metrics==null?"":metric(metrics.usageSeconds(),true),r.deletedAtEpochMs()==null?"":stamp(r.deletedAtEpochMs()));}
    private static Display proposed(Values v){return new Display(type(v.type()),"",time(v.start()),time(v.end()),v.source().label(),actual(v.actual().start().epochSecond()),actual(v.actual().end().epochSecond()),method(v.actual().start().method()),method(v.actual().end().method()),v.type()==AttendanceType.ABSENT?contact(v.contact()):"対象外",text(v.note()),"","","","");}
    private static String actual(Long n){return n==null?"未登録":SECOND.format(Instant.ofEpochSecond(n));}
    private static String minuteActual(Long n){return n==null?"未登録":MINUTE.format(Instant.ofEpochSecond(n));}
    private static String time(LocalTime t){return t==null?"未設定":t.toString();}
    private static String stamp(long n){return STAMP.format(Instant.ofEpochMilli(n));}
    private static String text(Object o){return o==null?"":o.toString();}
    private static String method(RegistrationMethod m){return m==null?"—":m==RegistrationMethod.QR?"QR":"手動";}
    private static String type(AttendanceType t){return switch(t){case ONSITE->"通所";case REMOTE->"在宅";case ABSENT->"欠席";};}
    private static String contact(String s){return s==null?"未確認／未設定":s.equals("CONTACTED")?"連絡あり":s.equals("NOT_CONTACTED")?"連絡なし":"不正な連絡状況";}
    private static String state(AttendanceState s){return switch(s){case UNCONFIRMED->"未確認";case ONSITE_IN_PROGRESS->"通所中";case ONSITE_FINISHED->"退所済み";case REMOTE_IN_PROGRESS->"在宅利用中";case REMOTE_FINISHED->"在宅利用終了";case END_MISSING->"終了未登録";case ABSENT->"欠席";case DELETED->"削除済み";};}
    private static String metric(AttendanceMetrics.Metric m,boolean seconds){return switch(m.status()){case DETERMINED->seconds?m.value()/60+"分（"+m.value()+"秒）":m.value()+"分";case UNDETERMINABLE->m.missingActual()?"判定不能（予定なし・実績未確定）":"判定不能（予定なし）";case UNCONFIRMED->"未確定";case NOT_APPLICABLE->"対象外";};}
    private static String operation(Operation o){return switch(o){case CREATE->"新規登録";case CORRECT->"編集";case DELETE->"論理削除";case RESTORE->"復元";};}
    private static String warning(Warning w){return switch(w){case SAME_TIME->"開始と終了が同じ時刻です。";case HISTORY_UNKNOWN->"対象日の在籍履歴が不明です。";case NON_ACTIVE->"対象日は非在籍です。";case OUTSIDE_ENROLLMENT->"在籍期間外です。";case DELETED_EXISTS->"削除済み勤怠があります。";case CORRECTION->"訂正内容を確認してください。";case DELETE->"論理削除します。実績・予定は保持されます。";case RESTORE->"復元対象と同日有効勤怠の有無を確認してください。";case PAST_SCHEDULE_LIMIT->"過去の予定を完全に復元できるとは限りません。";};}
    private StaffPrincipal active(HttpServletRequest r){var auth=SecurityContextHolder.getContext().getAuthentication();StaffPrincipal a=auth!=null&&auth.isAuthenticated()&&auth.getPrincipal() instanceof StaffPrincipal x?x:null;if(a==null||sessions.validate(SessionValidationFilter.handle(r),a,true)==null){SessionValidationFilter.close(r,sessions);return null;}return a;}
    private String resultError(HttpServletRequest r,HttpServletResponse p,Model m,Status s){if(s==Status.COMMIT_UNKNOWN||s==Status.COMMITTED_UNSAFE||s==Status.CLOCK_INVALID||s==Status.DENIED){SessionValidationFilter.close(r,sessions);m.asMap().clear();}return error(p,m,s);}
    private static String authError(HttpServletResponse p,Model m){error(p,m,Status.DENIED);p.setStatus(401);return "attendance/confirm";}
    private static Status userFailure(UserManagementResult.Status s){return switch(s){case DENIED->Status.DENIED;case NOT_FOUND->Status.NOT_FOUND;case INVALID_INPUT->Status.INPUT_INVALID;case UNAVAILABLE->Status.UNAVAILABLE;default->Status.INTERNAL_ERROR;};}
    private static String error(HttpServletResponse p,Model m,Status s){headers(p);p.setStatus(switch(s){case INPUT_INVALID,TOKEN_REJECTED->400;case NOT_FOUND->404;case DENIED->403;case ACTIVE_EXISTS,VERSION_CONFLICT,INVALID_STATE,TOKEN_MISMATCH,RECONFIRM_REQUIRED,CONFIRMATION_REQUIRED,IN_PROGRESS->409;case LIMIT_REACHED,UNAVAILABLE,ROLLED_BACK,COMMIT_UNKNOWN,COMMITTED_UNSAFE,CLOCK_INVALID->503;default->500;});m.addAttribute("errorCode",s.name());m.addAttribute("uncertain",s==Status.COMMIT_UNKNOWN||s==Status.COMMITTED_UNSAFE);m.addAttribute("rollback",s==Status.ROLLED_BACK);return "attendance/confirm";}
    private static void headers(HttpServletResponse p){p.setHeader("Cache-Control","no-store");p.setHeader("Referrer-Policy","no-referrer");}
    private static void exact(HttpServletRequest r,Set<String> allowed){for(var e:r.getParameterMap().entrySet())if(!allowed.contains(e.getKey())||e.getValue()==null||e.getValue().length!=1)throw invalid();}
    private static String required(HttpServletRequest r,String k){String v=r.getParameter(k);if(v==null)throw invalid();return v;}
    private static String nullable(String s){return s.isEmpty()?null:s;}
    private static long positive(String s){if(s==null||!s.matches("[0-9]{1,19}"))throw invalid();long n=Long.parseLong(s);if(n<=0)throw invalid();return n;}
    private static Long optionalId(String s){return s==null||s.isEmpty()?null:positive(s);}
    /** Shows which dashboard card / search produced the list (display only; params were already validated by DashboardController.condition). */
    static String filterLabel(HttpServletRequest r){
        if("INCOMPLETE".equals(r.getParameter("mode")))return "過去日終了未登録（全期間）";
        var parts=new java.util.ArrayList<String>();
        String t=r.getParameter("type"),st=r.getParameter("state"),l=r.getParameter("late"),e=r.getParameter("early");
        if("ONSITE".equals(t))parts.add("通所");else if("REMOTE".equals(t))parts.add("在宅");else if("ABSENT".equals(t))parts.add("欠席");
        if("UNCONFIRMED".equals(st))parts.add("未確認");
        if("YES".equals(l))parts.add("遅刻");else if("UNDETERMINABLE".equals(l))parts.add("遅刻判定不能");
        if("YES".equals(e))parts.add("早退");else if("UNDETERMINABLE".equals(e))parts.add("早退判定不能");else if("UNCONFIRMED".equals(e))parts.add("早退未確定");
        if(parts.isEmpty()){return r.getParameter("userId")!=null||r.getParameter("q")!=null?null:"在籍中";}
        return String.join("・",parts);
    }
    private static long page(HttpServletRequest r){String s=r.getParameter("page");return s==null?1:positive(s);}
    private LocalDate requestDate(HttpServletRequest r){var today=LocalDate.ofInstant(clock.instant(),JST);var raw=r.getParameter("date");var d=raw==null?today:date(raw);if(d.isAfter(today))throw invalid();return d;}
    private static LocalDate date(String s){if(s==null||!s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw invalid();var d=LocalDate.parse(s);if(d.getYear()<1000)throw invalid();return d;}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("INVALID_ATTENDANCE_WEB_INPUT");}
}
