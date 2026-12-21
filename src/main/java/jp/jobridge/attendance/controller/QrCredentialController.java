package jp.jobridge.attendance.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Set;
import jp.jobridge.attendance.dto.UserManagementResult.Status;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.QrCredentialIssuer;
import jp.jobridge.attendance.service.QrImagePng;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.UserService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** PORTFOLIO DEMO. Staff issue / reissue a user's QR credential in the browser. Authentication, authorization (MANAGE_USERS) and CSRF are enforced by the
 * existing SecurityFilterChain; the single write transaction is the operator console's (QrCredentialRepository). The raw token is rendered once
 * (Cache-Control: no-store), never logged, never stored; reloading the page cannot show it again. */
@Controller
public final class QrCredentialController {
    private static final Set<String> CONFIRM = Set.of("confirm", "_csrf");
    private final UserService users;
    private final SessionService sessions;
    private final ObjectProvider<QrCredentialIssuer> issuer;

    public QrCredentialController(UserService users, SessionService sessions, ObjectProvider<QrCredentialIssuer> issuer) {
        this.users = users; this.sessions = sessions; this.issuer = issuer;
    }

    @GetMapping("/users/{id:[0-9]+}/qr")
    String manage(@PathVariable("id") String rawId, HttpServletRequest request, HttpServletResponse response, Model model) {
        noStore(response);
        return page(rawId, request, response, model, null);
    }

    @PostMapping(value = "/users/{id:[0-9]+}/qr", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    String issue(@PathVariable("id") String rawId, HttpServletRequest request, HttpServletResponse response, Model model) {
        noStore(response);
        var service = issuer.getIfAvailable();
        final long id;
        try {
            for (var e : request.getParameterMap().entrySet()) if (!CONFIRM.contains(e.getKey()) || e.getValue() == null || e.getValue().length != 1) throw new IllegalArgumentException();
            if (!"yes".equals(request.getParameter("confirm"))) return page(rawId, request, response, model, "確認のチェックを入れてから、押してください。");
            id = Long.parseLong(rawId);
        } catch (RuntimeException invalid) { response.setStatus(400); return page(rawId, request, response, model, "入力が正しくありません。"); }
        var actor = active(request);
        if (actor == null || service == null || !service.available()) { response.setStatus(401); model.addAttribute("message", "ログインし直してください。"); return "qr/manage"; }
        var detail = users.getDetail(SessionValidationFilter.handle(request), actor, id);
        if (detail.status() != Status.SUCCESS) { response.setStatus(403); model.addAttribute("message", "この利用者のQRは、発行できません。"); return "qr/manage"; }
        var result = service.issueOrReissue(actor.staffId(), actor.authVersion(), id);
        switch (result.status()) {
            case ISSUED, REISSUED -> {
                model.addAttribute("userId", id);
                model.addAttribute("userName", detail.user().name());
                model.addAttribute("reissued", result.status() == QrCredentialIssuer.Status.REISSUED);
                model.addAttribute("token", result.token());
                model.addAttribute("image", QrImagePng.dataUri(result.token(), 360));
                return "qr/issued";
            }
            case UNKNOWN -> { return page(rawId, request, response, model, "結果を確定できません。自動で再実行しません。状態を確認してから、もう一度、操作してください。"); }
            default -> { return page(rawId, request, response, model, "発行できませんでした。利用者の状態を確認してください(在籍中の利用者のみ)。"); }
        }
    }

    private String page(String rawId, HttpServletRequest request, HttpServletResponse response, Model model, String message) {
        final long id;
        try { id = Long.parseLong(rawId); } catch (NumberFormatException invalid) { response.setStatus(400); model.addAttribute("message", "入力が正しくありません。"); return "qr/manage"; }
        var actor = active(request);
        var service = issuer.getIfAvailable();
        if (actor == null || service == null || !service.available()) { response.setStatus(401); model.addAttribute("message", "ログインし直してください。"); return "qr/manage"; }
        var detail = users.getDetail(SessionValidationFilter.handle(request), actor, id);
        if (detail.status() != Status.SUCCESS) { response.setStatus(404); model.addAttribute("message", "利用者が見つかりません。"); return "qr/manage"; }
        model.addAttribute("userId", id);
        model.addAttribute("userName", detail.user().name());
        model.addAttribute("held", service.held(id).name());
        model.addAttribute("message", message);
        return "qr/manage";
    }

    private StaffPrincipal active(HttpServletRequest request) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        var actor = auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof StaffPrincipal p ? p : null;
        if (actor == null || sessions.validate(SessionValidationFilter.handle(request), actor, true) == null) { SessionValidationFilter.close(request, sessions); return null; }
        return actor;
    }
    private static void noStore(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store"); response.setHeader("Pragma", "no-cache"); response.setHeader("Referrer-Policy", "no-referrer");
    }
}
