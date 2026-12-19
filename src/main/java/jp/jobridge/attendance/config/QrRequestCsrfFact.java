package jp.jobridge.attendance.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.web.filter.OncePerRequestFilter;

/** Server-side fact "this POST already passed Spring Security's CsrfFilter". The filter is placed after CsrfFilter in the
 * terminal chain, so an invalid or missing token never reaches it. Request parameters can never set the fact. */
final class QrRequestCsrfFact {
    private static final ThreadLocal<Boolean> VERIFIED = new ThreadLocal<>();
    private QrRequestCsrfFact() { }
    static boolean verified() { return Boolean.TRUE.equals(VERIFIED.get()); }

    static final class Filter extends OncePerRequestFilter {
        @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            try {
                if ("POST".equals(request.getMethod())) VERIFIED.set(Boolean.TRUE); else VERIFIED.remove();
                chain.doFilter(request, response);
            } finally { VERIFIED.remove(); }
        }
    }
}
