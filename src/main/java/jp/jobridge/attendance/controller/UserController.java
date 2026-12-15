package jp.jobridge.attendance.controller;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jp.jobridge.attendance.dto.UserManagementResult.Status;
import jp.jobridge.attendance.model.User;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.ScheduleService;
import jp.jobridge.attendance.service.UserChangePolicy.Confirmation;
import jp.jobridge.attendance.service.UserChangePolicy.Input;
import jp.jobridge.attendance.service.UserInputPolicy;
import jp.jobridge.attendance.service.UserService;
import jp.jobridge.attendance.service.UserService.Step;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** HTTP adapter only. CSRF is enforced by the existing SecurityFilterChain. */
@Controller
public final class UserController {
    private static final ZoneId JST = ZoneId.of("Asia/Tokyo");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu/MM/dd HH:mm:ss").withZone(JST);
    private static final Map<UserStatus,String> LABELS = Map.of(UserStatus.ACTIVE,"在籍中",UserStatus.SUSPENDED,"休止中",UserStatus.GRADUATED,"卒業／就職",UserStatus.ENDED,"その他利用終了");
    private static final Set<String> SEARCH = Set.of("q","state","page");
    private static final Set<String> CREATE = Set.of("name","kana","start","end","state","token","step","_csrf");
    private static final Set<String> UPDATE = Set.of("name","kana","start","end","state","token","step","version","effective","_csrf");
    private final UserService users;
    private final ScheduleService schedules;
    private final SessionService sessions;
    private final Clock clock;
    private final UserInputPolicy input = new UserInputPolicy();

    public UserController(UserService users, SessionService sessions, Clock clock, ScheduleService schedules) {
        this.users=users; this.sessions=sessions; this.clock=clock; this.schedules=schedules;
    }

    @GetMapping("/users")
    String list(HttpServletRequest request, HttpServletResponse response, Model model) {
        noStore(response);
        final long page;
        final UserStatus state;
        final String query;
        try {
            exactParameters(request,SEARCH);
            String raw=param(request,"page"); page=raw==null?1:positive(raw);
            if(page-1>Long.MAX_VALUE/20) throw invalid();
            String filter=param(request,"state");
            state=filter==null?UserStatus.ACTIVE:"ALL".equals(filter)?null:UserStatus.valueOf(filter);
            query=input.normalizeKana(param(request,"q"));
        } catch(RuntimeException invalid) { return error(response,model,Status.INVALID_INPUT); }
        var actor=active(request);
        if(actor==null) return authError(response,model);
        var result=users.search(SessionValidationFilter.handle(request),actor,query,state,page);
        if(result.status()!=Status.SUCCESS) return error(response,model,result.status());
        common(model);
        model.addAttribute("users",result.users()); model.addAttribute("total",result.total());
        model.addAttribute("q",query==null?"":query); model.addAttribute("stateFilter",state==null?"ALL":state.name());
        long max=result.total()==0?1:(result.total()-1)/20+1;
        model.addAttribute("page",result.page()); model.addAttribute("maxPage",max);
        model.addAttribute("previous",result.page()>1?result.page()-1:null);
        model.addAttribute("next",result.page()<max?result.page()+1:null);
        return "users/list";
    }

    @GetMapping("/users/new")
    String createForm(HttpServletRequest request,HttpServletResponse response,Model model) {
        noStore(response);
        if(!request.getParameterMap().isEmpty()) return error(response,model,Status.INVALID_INPUT);
        var actor=active(request);
        if(actor==null) return authError(response,model);
        var issued=users.issue(SessionValidationFilter.handle(request),actor);
        if(issued.status()!=Status.ISSUED) return error(response,model,issued.status());
        return form(model,0,0,new Input("",null,today(),null,UserStatus.ACTIVE),null,issued.token(),"INPUT",Set.of());
    }

    @GetMapping("/users/{id:[0-9]+}")
    String detail(@PathVariable("id") String rawId,HttpServletRequest request,HttpServletResponse response,Model model) {
        noStore(response);
        final long id;
        try { exactParameters(request,Set.of()); id=positive(rawId); }
        catch(RuntimeException invalid) { return error(response,model,Status.INVALID_INPUT); }
        var actor=active(request);
        if(actor==null) return authError(response,model);
        var result=users.getDetail(SessionValidationFilter.handle(request),actor,id);
        if(result.status()!=Status.SUCCESS) return error(response,model,result.status());
        common(model);
        model.addAttribute("target",result.user());
        model.addAttribute("scheduleAvailable",schedules.available());
        model.addAttribute("created",TIME.format(Instant.ofEpochMilli(result.user().createdAtEpochMs())));
        model.addAttribute("updated",TIME.format(Instant.ofEpochMilli(result.user().updatedAtEpochMs())));
        model.addAttribute("histories",result.histories().stream().map(h->new HistoryView(h.effectiveFromDate(),h.status(),h.enrollmentStartDate(),h.enrollmentEndDate(),h.recordedByStaffId(),TIME.format(Instant.ofEpochMilli(h.recordedAtEpochMs())))).toList());
        return "users/detail";
    }
    public record HistoryView(LocalDate effective,UserStatus state,LocalDate start,LocalDate end,long staffId,String recorded) {}

    @GetMapping("/users/{id:[0-9]+}/edit")
    String editForm(@PathVariable("id") String rawId,HttpServletRequest request,HttpServletResponse response,Model model) {
        noStore(response);
        final long id;
        try { exactParameters(request,Set.of()); id=positive(rawId); }
        catch(RuntimeException invalid) { return error(response,model,Status.INVALID_INPUT); }
        var actor=active(request);
        if(actor==null) return authError(response,model);
        var handle=SessionValidationFilter.handle(request);
        var detail=users.getDetail(handle,actor,id);
        if(detail.status()!=Status.SUCCESS) return error(response,model,detail.status());
        var issued=users.issue(handle,actor);
        if(issued.status()!=Status.ISSUED) return error(response,model,issued.status());
        User u=detail.user();
        return form(model,id,u.version(),new Input(u.name(),u.nameKana(),u.enrollmentStartDate(),u.enrollmentEndDate(),u.status()),today(),issued.token(),"INPUT",Set.of());
    }

    @PostMapping(value="/users",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    String create(HttpServletRequest request,HttpServletResponse response,Model model) {
        return mutate(null,request,response,model);
    }
    @PostMapping(value="/users/{id:[0-9]+}",consumes=MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    String update(@PathVariable("id") String rawId,HttpServletRequest request,HttpServletResponse response,Model model) {
        return mutate(rawId,request,response,model);
    }
    private String mutate(String rawId,HttpServletRequest request,HttpServletResponse response,Model model) {
        noStore(response);
        boolean creating=rawId==null;
        final long id,version;
        final LocalDate effective;
        final Input value;
        final String token;
        final Step step;
        try {
            // Never accept token or mutation fields in the URL, duplicated fields or extra binding fields.
            if(request.getQueryString()!=null) throw invalid();
            exactParameters(request,creating?CREATE:UPDATE);
            id=creating?0:positive(rawId); version=creating?0:positive(param(request,"version"));
            effective=creating?null:date(param(request,"effective"),false);
            token=param(request,"token");
            if(token==null || !token.matches("[A-Za-z0-9_-]{43}")) throw invalid();
            step=Step.valueOf(param(request,"step"));
            LocalDate start=date(param(request,"start"),false),end=date(param(request,"end"),true);
            value=new Input(input.normalizeName(param(request,"name")),input.normalizeKana(param(request,"kana")),start,end,UserStatus.valueOf(param(request,"state")));
            if(input.validatePeriod(start,end)!=UserInputPolicy.Result.VALID) throw invalid();
        } catch(RuntimeException invalid) { return error(response,model,Status.INVALID_INPUT); }
        var actor=active(request);
        if(actor==null) return authError(response,model);
        var handle=SessionValidationFilter.handle(request);
        var result=creating?users.createUser(handle,actor,token,value,step,request.getRemoteAddr()):
                users.updateUser(handle,actor,token,id,version,value,effective,step,request.getRemoteAddr());
        switch(result.status()) {
            case CREATED, UPDATED, UNCHANGED, ALREADY_COMPLETED -> {
                response.setStatus(303); response.setHeader("Location",request.getContextPath()+"/users/"+result.userId()); return null;
            }
            case CONFIRMATION_REQUIRED -> { return form(model,id,version,value,effective,token,"CONFIRM",result.confirmations()); }
            case READY, CONFIRMED -> { return form(model,id,version,value,effective,token,"SUBMIT",Set.of()); }
            case COMMIT_UNKNOWN, COMMITTED_UNSAFE -> {
                SessionValidationFilter.close(request,sessions); return error(response,model,result.status());
            }
            default -> { return error(response,model,result.status()); }
        }
    }

    private String form(Model model,long id,long version,Input value,LocalDate effective,String token,String stage,Set<Confirmation> reasons) {
        common(model);
        model.addAttribute("creating",id==0); model.addAttribute("targetId",id); model.addAttribute("version",version);
        model.addAttribute("effective",effective); model.addAttribute("value",value); model.addAttribute("token",token);
        model.addAttribute("stage",stage); model.addAttribute("duplicate",reasons.contains(Confirmation.DUPLICATE_NAME));
        model.addAttribute("statusChange",reasons.contains(Confirmation.STATUS_CHANGE));
        model.addAttribute("actionPath",id==0?"/users":"/users/"+id);
        return "users/form";
    }
    private static void common(Model model) { model.addAttribute("states",UserStatus.values()); model.addAttribute("labels",LABELS); }
    private LocalDate today() { return LocalDate.ofInstant(clock.instant(),JST); }
    private StaffPrincipal active(HttpServletRequest request) {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        var actor=auth!=null && auth.isAuthenticated() && auth.getPrincipal() instanceof StaffPrincipal p?p:null;
        if(actor==null || sessions.validate(SessionValidationFilter.handle(request),actor,true)==null) {
            SessionValidationFilter.close(request,sessions); return null;
        }
        return actor;
    }
    private static String authError(HttpServletResponse response,Model model) {
        error(response,model,Status.DENIED); response.setStatus(401); return "users/form";
    }
    private static String error(HttpServletResponse response,Model model,Status status) {
        noStore(response);
        response.setStatus(switch(status) {
            case DENIED -> 403;
            case INVALID_INPUT,TOKEN_REJECTED -> 400;
            case NOT_FOUND -> 404;
            case CONFLICT,PROCESSING,RECONFIRM_REQUIRED -> 409;
            case CAPACITY,UNAVAILABLE,CLOCK_REGRESSION,NOT_STARTED,ROLLED_BACK,COMMIT_UNKNOWN,COMMITTED_UNSAFE -> 503;
            default -> 500;
        });
        model.addAttribute("errorCode",status.name());
        model.addAttribute("uncertain",status==Status.COMMIT_UNKNOWN||status==Status.COMMITTED_UNSAFE);
        return "users/form";
    }
    private static void noStore(HttpServletResponse response) { response.setHeader("Cache-Control","no-store"); response.setHeader("Referrer-Policy","no-referrer"); }
    private static void exactParameters(HttpServletRequest request,Set<String> allowed) {
        for(var e:request.getParameterMap().entrySet()) if(!allowed.contains(e.getKey()) || e.getValue()==null || e.getValue().length!=1) throw invalid();
    }
    private static String param(HttpServletRequest request,String key) { return request.getParameter(key); }
    private static long positive(String value) {
        if(value==null || !value.matches("[0-9]{1,19}")) throw invalid();
        long n=Long.parseLong(value); if(n<=0) throw invalid(); return n;
    }
    private static LocalDate date(String value,boolean optional) {
        if(optional && (value==null||value.isEmpty())) return null;
        if(value==null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid();
        return LocalDate.parse(value);
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("INVALID_USER_WEB_INPUT"); }
}
