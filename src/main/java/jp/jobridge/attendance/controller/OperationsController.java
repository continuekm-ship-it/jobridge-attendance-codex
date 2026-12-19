package jp.jobridge.attendance.controller;

import java.time.*;
import java.util.Set;
import jakarta.servlet.http.*;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository.*;
import jp.jobridge.attendance.security.*;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.operations.*;
import jp.jobridge.attendance.service.operations.OperationsService.Status;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;

/** Exact routes only. No raw models, downloads, restore, deletion, dump or task launch. */
@Controller
public final class OperationsController {
    private final OperationsService operations;
    private final SessionService sessions;
    private final Clock clock;
    public OperationsController(OperationsService operations,SessionService sessions,Clock clock){
        this.operations=operations;this.sessions=sessions;this.clock=clock;
    }
    @GetMapping("/admin/settings")
    String settings(HttpServletRequest r,HttpServletResponse p,Model m){
        String page="settings";headers(p,m,page);
        if(!exact(r,Set.of()))return error(p,m,Status.INVALID);
        var a=DashboardController.principal();var h=SessionValidationFilter.handle(r);
        if(!start(r,p,m,a,h,Permission.MANAGE_SETTINGS))return "operations";
        var result=operations.getSettings(h,a);
        if(!complete(r,p,m,a,h,result.status(),Permission.MANAGE_SETTINGS))return "operations";
        m.addAttribute("setting",result.data());m.addAttribute("idleMinutes",SessionPolicy.IDLE_TIMEOUT.toMinutes());
        m.addAttribute("absoluteHours",SessionPolicy.ABSOLUTE_TIMEOUT.toHours());
        m.addAttribute("retentionDays",BackupRetentionPolicy.MINIMUM.toDays());m.addAttribute("dataReady",true);
        return "operations";
    }
    @PostMapping("/admin/settings")
    String change(HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p,m,"settings");
        if(r.getQueryString()!=null||!exact(r,Set.of("key","value","version","_csrf"))||!form(r))return error(p,m,Status.INVALID);
        long version;
        try{version=positive(r.getParameter("version"));}catch(RuntimeException ex){return error(p,m,Status.INVALID);}
        var a=DashboardController.principal();var h=SessionValidationFilter.handle(r);
        if(!start(r,p,m,a,h,Permission.MANAGE_SETTINGS))return "operations";
        m.addAttribute("writeAttempt",true);
        var result=operations.changeSetting(h,a,r.getParameter("key"),r.getParameter("value"),version);
        if(!complete(r,p,m,a,h,result,Permission.MANAGE_SETTINGS))return "operations";
        p.setStatus(303);p.setHeader("Location",r.getContextPath()+"/admin/settings");
        m.addAttribute("changeConfirmed",true);return "operations";
    }
    @GetMapping("/admin/logs")
    String logs(HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p,m,"logs");
        AuditQuery query;
        try{
            if(!exact(r,Set.of("from","through","kind","result")))throw invalid();
            String f=r.getParameter("from"),t=r.getParameter("through");
            if((f==null)!=(t==null))throw invalid();
            LocalDate today=LocalDate.ofInstant(clock.instant(),jp.jobridge.attendance.repository.operations.OperationsReadRepository.JST);
            query=new AuditQuery(f==null?today:date(f),t==null?today:date(t),
                    optional(AuditKind.class,r.getParameter("kind")),
                    optional(OperationAuditPolicy.Result.class,r.getParameter("result")));
        }catch(RuntimeException ex){return error(p,m,Status.INVALID);}
        var a=DashboardController.principal();var h=SessionValidationFilter.handle(r);
        if(!start(r,p,m,a,h,Permission.VIEW_OPERATION_LOGS))return "operations";
        var result=operations.audit(h,a,query);
        if(!complete(r,p,m,a,h,result.status(),Permission.VIEW_OPERATION_LOGS))return "operations";
        m.addAttribute("audit",result.data());m.addAttribute("kinds",AuditKind.values());
        m.addAttribute("dataReady",true);return "operations";
    }
    @GetMapping("/backups")
    String backups(HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p,m,"backups");
        if(!exact(r,Set.of()))return error(p,m,Status.INVALID);
        var a=DashboardController.principal();var h=SessionValidationFilter.handle(r);
        if(!start(r,p,m,a,h,Permission.VIEW_BACKUPS))return "operations";
        var result=operations.backups(h,a);
        if(!complete(r,p,m,a,h,result.status(),Permission.VIEW_BACKUPS))return "operations";
        m.addAttribute("backup",result.data());m.addAttribute("dataReady",true);
        return "operations";
    }
    @PostMapping("/backups/run")
    String manual(HttpServletRequest r,HttpServletResponse p,Model m){
        headers(p,m,"backups");
        if(r.getQueryString()!=null||!exact(r,Set.of("_csrf")))return error(p,m,Status.INVALID);
        var a=DashboardController.principal();var h=SessionValidationFilter.handle(r);
        if(!start(r,p,m,a,h,Permission.MANUAL_BACKUP))return "operations";
        error(p,m,operations.manualBackup(h,a));return "operations";
    }
    private static void headers(HttpServletResponse p,Model m,String page){
        p.setHeader("Cache-Control","no-store");p.setHeader("Referrer-Policy","no-referrer");
        m.addAttribute("page",page);m.addAttribute("dataReady",false);m.addAttribute("canAdmin",false);m.addAttribute("warning",false);
    }
    private boolean start(HttpServletRequest r,HttpServletResponse p,Model m,StaffPrincipal a,
                          SessionService.Handle h,Permission permission){
        if(a==null||sessions.validate(h,a,true)==null){
            SessionValidationFilter.close(r,sessions);p.setStatus(401);m.addAttribute("errorCode","DENIED");return false;
        }
        if(!OperationsService.permitted(a,permission)){error(p,m,Status.DENIED);return false;}
        return true;
    }
    private boolean complete(HttpServletRequest r,HttpServletResponse p,Model m,StaffPrincipal a,
                             SessionService.Handle h,Status status,Permission permission){
        if(status==Status.DENIED){SessionValidationFilter.close(r,sessions);error(p,m,status);return false;}
        if(status!=Status.READY){error(p,m,status);return false;}
        var session=sessions.validate(h,a,false);
        if(session==null||session.mustChangePassword()||!OperationsService.permitted(a,permission)){
            SessionValidationFilter.close(r,sessions);error(p,m,Status.DENIED);return false;
        }
        m.addAttribute("canAdmin",OperationsService.permitted(a,Permission.MANAGE_SETTINGS));
        m.addAttribute("warning",session.warning());return true;
    }
    private static String error(HttpServletResponse p,Model m,Status status){
        p.setStatus(switch(status){case DENIED->403;case INVALID->400;case CONFLICT->409;
                case UNAVAILABLE,UNKNOWN,ROLLED_BACK->503;case READY->500;});
        m.addAttribute("errorCode",status.name());return "operations";
    }
    private static boolean exact(HttpServletRequest r,Set<String> keys){
        for(var e:r.getParameterMap().entrySet())
            if(!keys.contains(e.getKey())||e.getValue()==null||e.getValue().length!=1)return false;
        return true;
    }
    private static boolean form(HttpServletRequest r){
        String type=r.getContentType();return type!=null&&
                type.split(";",2)[0].equalsIgnoreCase("application/x-www-form-urlencoded");
    }
    private static long positive(String s){if(s==null||!s.matches("[0-9]{1,19}"))throw invalid();long n=Long.parseLong(s);if(n<=0)throw invalid();return n;}
    private static LocalDate date(String s){if(s==null||!s.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw invalid();return LocalDate.parse(s);}
    private static <E extends Enum<E>> E optional(Class<E> t,String s){return s==null||s.isEmpty()?null:Enum.valueOf(t,s);}
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("INVALID_OPERATION_WEB_INPUT");}
}
