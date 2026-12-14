package jp.jobridge.attendance.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jp.jobridge.attendance.dto.StaffManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.StaffManagementService;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public final class StaffManagementController {
    private final StaffManagementService management;
    private final SessionService sessions;
    public StaffManagementController(StaffManagementService management,SessionService sessions) { this.management=management; this.sessions=sessions; }

    @GetMapping("/admin/staff")
    String list(HttpServletResponse response,Model model) {
        noStore(response);
        var result=management.list(principal());
        if(result.status()!=Status.SUCCESS) return error(response,model,result.status());
        model.addAttribute("staff",result.staff());
        return "staff/list";
    }
    @GetMapping("/admin/staff/new")
    String createForm(HttpServletResponse response,Model model) {
        noStore(response);
        // Recheck current authority even for a form without data.
        var result=management.list(principal());
        if(result.status()!=Status.SUCCESS) return error(response,model,result.status());
        model.addAttribute("creating",true); return "staff/form";
    }
    @GetMapping("/admin/staff/edit")
    String editForm(@RequestParam(required=false) Long id,HttpServletResponse response,Model model) {
        noStore(response);
        if(id==null || id<=0) return error(response,model,Status.INVALID_INPUT);
        var result=management.list(principal());
        if(result.status()!=Status.SUCCESS) return error(response,model,result.status());
        var target=result.staff().stream().filter(a->a.id()==id).findFirst().orElse(null);
        if(target==null) return error(response,model,Status.NOT_FOUND);
        model.addAttribute("target",target); model.addAttribute("self",target.id()==principal().staffId());
        return "staff/form";
    }
    @PostMapping("/admin/staff/create")
    String create(@RequestParam(required=false) String loginId,@RequestParam(required=false) String name,
                  @RequestParam(required=false) String role,@RequestParam(required=false) String password,
                  @RequestParam(required=false) String confirmation,HttpServletRequest request,HttpServletResponse response,Model model) {
        return finish(management.create(principal(),loginId,name,role(role),password,confirmation,request.getRemoteAddr()),request,response,model);
    }
    @PostMapping("/admin/staff/name")
    String rename(@RequestParam(required=false) Long id,@RequestParam(required=false) Long version,@RequestParam(required=false) String name,
                  HttpServletRequest request,HttpServletResponse response,Model model) {
        return finish(management.rename(principal(),value(id),value(version),name,request.getRemoteAddr()),request,response,model);
    }
    @PostMapping("/admin/staff/role")
    String changeRole(@RequestParam(required=false) Long id,@RequestParam(required=false) Long version,@RequestParam(required=false) String role,
                      HttpServletRequest request,HttpServletResponse response,Model model) {
        return finish(management.changeRole(principal(),value(id),value(version),role(role),request.getRemoteAddr()),request,response,model);
    }
    @PostMapping("/admin/staff/deactivate")
    String deactivate(@RequestParam(required=false) Long id,@RequestParam(required=false) Long version,HttpServletRequest request,HttpServletResponse response,Model model) {
        return finish(management.deactivate(principal(),value(id),value(version),request.getRemoteAddr()),request,response,model);
    }
    @PostMapping("/admin/staff/reactivate")
    String reactivate(@RequestParam(required=false) Long id,@RequestParam(required=false) Long version,@RequestParam(required=false) String password,
                      @RequestParam(required=false) String confirmation,HttpServletRequest request,HttpServletResponse response,Model model) {
        return finish(management.reactivate(principal(),value(id),value(version),password,confirmation,request.getRemoteAddr()),request,response,model);
    }
    @PostMapping("/admin/staff/reset-password")
    String reset(@RequestParam(required=false) Long id,@RequestParam(required=false) Long version,@RequestParam(required=false) String password,
                 @RequestParam(required=false) String confirmation,HttpServletRequest request,HttpServletResponse response,Model model) {
        return finish(management.reset(principal(),value(id),value(version),password,confirmation,request.getRemoteAddr()),request,response,model);
    }
    private String finish(Status status,HttpServletRequest request,HttpServletResponse response,Model model) {
        noStore(response);
        if(status==Status.COMMIT_UNKNOWN || status==Status.COMMITTED_UNSAFE) SessionValidationFilter.close(request,sessions);
        if(status==Status.SUCCESS || status==Status.NO_CHANGE) {
            response.setStatus(303); response.setHeader("Location",request.getContextPath()+"/admin/staff"); return null;
        }
        return error(response,model,status);
    }
    private static String error(HttpServletResponse response,Model model,Status status) {
        noStore(response);
        response.setStatus(switch(status) {
            case DENIED -> 403;
            case INVALID_INPUT -> 400;
            case NOT_FOUND -> 404;
            case CONFLICT,DUPLICATE_LOGIN,LAST_ADMIN_PROTECTED -> 409;
            case RATE_LIMIT -> 429;
            case BUSY,UNAVAILABLE -> 503;
            default -> 500;
        });
        // Only a fixed public code, no input or exception in model.
        model.addAttribute("errorCode",status.name());
        model.addAttribute("uncertain",status==Status.COMMIT_UNKNOWN || status==Status.COMMITTED_UNSAFE);
        return "staff/form";
    }
    private static void noStore(HttpServletResponse response) { response.setHeader("Cache-Control","no-store"); }
    private static StaffPrincipal principal() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        return auth!=null && auth.isAuthenticated() && auth.getPrincipal() instanceof StaffPrincipal p?p:null;
    }
    private static long value(Long value) { return value==null?0:value; }
    private static StaffRole role(String value) { try{return StaffRole.valueOf(value);}catch(IllegalArgumentException|NullPointerException e){return null;} }
}
