package jp.jobridge.attendance.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jp.jobridge.attendance.dto.AuthenticationResult.Status;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.security.StaffAuthenticationProvider;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.service.PasswordChangeService;
import jp.jobridge.attendance.service.SessionService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public final class AuthController {
    private final StaffAuthenticationProvider provider;
    private final PasswordChangeService passwords;
    private final SessionService sessions;
    private final HttpSessionSecurityContextRepository contexts;
    private final HttpSessionCsrfTokenRepository csrf;

    public AuthController(StaffAuthenticationProvider provider, PasswordChangeService passwords,
            SessionService sessions, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrf) {
        this.provider = provider;
        this.passwords = passwords;
        this.sessions = sessions;
        this.contexts = contexts;
        this.csrf = csrf;
    }

    @GetMapping("/login")
    String login() { return "auth/login"; }

    @PostMapping("/login")
    String login(@RequestParam(required = false) String loginId,
            @RequestParam(required = false) String password, HttpServletRequest request,
            HttpServletResponse response, Model model) {
        try {
            var authentication = provider.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(loginId, password), request.getRemoteAddr());
            var principal = (StaffPrincipal) authentication.getPrincipal();
            request.getSession();
            request.changeSessionId();
            request.getSession().setAttribute(SessionService.ATTRIBUTE, sessions.open(principal));
            csrf.saveToken(null, request, response);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
            contexts.saveContext(context, request, response);
            return redirect(request, response, principal.mustChangePassword() ? "/password" : "/session/status");
        } catch (StaffAuthenticationProvider.Failed failure) {
            return error(response, model, failure.status(), "auth/login");
        }
    }

    @PostMapping("/logout")
    String logout(HttpServletRequest request, HttpServletResponse response) {
        SessionValidationFilter.close(request, sessions);
        return redirect(request, response, "/login");
    }

    @GetMapping("/password")
    String password() { return "auth/password"; }

    @PostMapping("/password")
    String password(@RequestParam(required = false) String currentPassword,
            @RequestParam(required = false) String newPassword,
            @RequestParam(required = false) String confirmation, HttpServletRequest request,
            HttpServletResponse response, Model model) {
        Status status = passwords.change(principal(), currentPassword, newPassword, confirmation, request.getRemoteAddr());
        if (status == Status.SUCCESS || status == Status.COMMIT_UNKNOWN) {
            SessionValidationFilter.close(request, sessions);
        }
        if (status == Status.SUCCESS) return redirect(request, response, "/login");
        return error(response, model, status, "auth/password");
    }

    @GetMapping("/session/status")
    ResponseEntity<SessionStatus> status(HttpServletRequest request) {
        return sessionResponse((SessionStatus) request.getAttribute(SessionValidationFilter.STATUS));
    }

    @PostMapping("/session/continue")
    ResponseEntity<SessionStatus> extend(HttpServletRequest request) {
        SessionStatus status = sessions.validate(SessionValidationFilter.handle(request), principal(), true);
        if (status == null) {
            SessionValidationFilter.close(request, sessions);
        }
        return sessionResponse(status);
    }

    private ResponseEntity<SessionStatus> sessionResponse(SessionStatus status) {
        return status == null ? ResponseEntity.status(401).build() : ResponseEntity.ok(status);
    }

    private StaffPrincipal principal() {
        return (StaffPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }

    private String redirect(HttpServletRequest request, HttpServletResponse response, String path) {
        response.setStatus(303);
        response.setHeader("Location", request.getContextPath() + path);
        return null;
    }

    private String error(HttpServletResponse response, Model model, Status status, String view) {
        response.setStatus(switch (status) {
            case AUTH_FAILED -> 401;
            case INVALID_INPUT -> 400;
            case CONFLICT -> 409;
            case RATE_LIMIT -> 429;
            case BUSY, UNAVAILABLE -> 503;
            case INTERNAL_ERROR, COMMIT_UNKNOWN, SUCCESS -> 500;
        });
        model.addAttribute("errorCode", status == Status.COMMIT_UNKNOWN ? Status.INTERNAL_ERROR : status);
        return view;
    }
}
