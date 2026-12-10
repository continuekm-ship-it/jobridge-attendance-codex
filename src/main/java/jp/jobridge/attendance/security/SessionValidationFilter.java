package jp.jobridge.attendance.security;

import java.io.IOException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.service.SessionService;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

public final class SessionValidationFilter extends OncePerRequestFilter {
    public static final String STATUS = SessionValidationFilter.class.getName();
    private final SessionService sessions;

    public SessionValidationFilter(SessionService sessions) {
        this.sessions = sessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof StaffPrincipal principal) {
            SessionStatus status = sessions.validate(handle(request), principal, false);
            if (status == null) {
                close(request, sessions);
            } else {
                request.setAttribute(STATUS, status);
            }
        }
        chain.doFilter(request, response);
    }

    public static SessionService.Handle handle(HttpServletRequest request) {
        try {
            HttpSession session = request.getSession(false);
            Object value = session == null ? null : session.getAttribute(SessionService.ATTRIBUTE);
            return value instanceof SessionService.Handle handle ? handle : null;
        } catch (IllegalStateException expired) {
            return null;
        }
    }

    public static void close(HttpServletRequest request, SessionService sessions) {
        sessions.invalidate(handle(request));
        try {
            HttpSession session = request.getSession(false);
            if (session != null) session.invalidate();
        } catch (IllegalStateException alreadyInvalid) {
            // A concurrent request already invalidated the session.
        }
        SecurityContextHolder.clearContext();
    }
}
