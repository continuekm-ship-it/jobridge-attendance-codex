package jp.jobridge.attendance.config;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import jp.jobridge.attendance.repository.QrPunchRepository.LookupResult;
import jp.jobridge.attendance.repository.QrPunchRepository.LookupState;
import jp.jobridge.attendance.service.QrGuardService;
import jp.jobridge.attendance.service.QrTokenGenerator;
import jp.jobridge.attendance.service.QrWebPresentation;
import jp.jobridge.attendance.service.TerminalAuthenticationService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** QR-IMPL09: terminal punch endpoints. Explicit registration only (see QrTerminalWebConfiguration), not imported by the
 * application. The terminal id and token come from an HttpOnly cookie; the raw QR is a POST body parameter only (never a URL,
 * never logged, never stored here). Authentication, CSRF-fact, guard states and the 3 s display rule are enforced by
 * QrGuardService; this class only maps HTTP to it. Denials carry no detail (no oracle). */
final class QrTerminalWebHandler {
    static final String COOKIE = "jobridge_terminal";
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,17}");
    private final QrGuardService service;
    private final QrWebPresentation presentation = new QrWebPresentation();
    private final TerminalAuthenticationService terminalAuth = new TerminalAuthenticationService();
    private final QrTokenGenerator tokens = new QrTokenGenerator();
    /** Single punch terminal assumption: one in-memory receipt per terminal; lost on restart (admin reconcile covers it). */
    private final Map<Long, QrGuardService.Receipt> receipts = new ConcurrentHashMap<>();

    QrTerminalWebHandler(QrGuardService service) { this.service = service; }

    private record Credential(long terminalId, String token) { }

    private Credential credential(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) return null;
        for (Cookie c : cookies) {
            if (!COOKIE.equals(c.getName()) || c.getValue() == null) continue;
            int dot = c.getValue().indexOf('.');
            if (dot <= 0) return null;
            String id = c.getValue().substring(0, dot), token = c.getValue().substring(dot + 1);
            if (!ID.matcher(id).matches() || !terminalAuth.validFormat(token)) return null;
            return new Credential(Long.parseLong(id), token);
        }
        return null;
    }

    private static ServerResponse json(HttpStatus status, Map<String, Object> body) {
        return ServerResponse.status(status).contentType(MediaType.APPLICATION_JSON).header("Cache-Control", "no-store").body(body);
    }
    private static ServerResponse denied() { return json(HttpStatus.FORBIDDEN, Map.of("status", "DENIED")); }
    private static String param(ServerRequest r, String name) { return r.param(name).orElse(null); }

    ServerResponse page(ServerRequest request) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("enrolled", credential(request.servletRequest()) != null);
        Object csrf = request.servletRequest().getAttribute("_csrf");
        if (csrf instanceof org.springframework.security.web.csrf.CsrfToken t) {
            model.put("csrfHeader", t.getHeaderName());
            model.put("csrfToken", t.getToken());
        }
        return ServerResponse.ok().header("Cache-Control", "no-store").render("qr/terminal", model);
    }

    /** Sets the HttpOnly cookie. The token is validated by QrGuardService on every later call, never trusted here. */
    ServerResponse enroll(ServerRequest request) {
        String id = param(request, "terminalId"), token = param(request, "token");
        if (id == null || token == null || !ID.matcher(id).matches() || !terminalAuth.validFormat(token)) return denied();
        var cookie = org.springframework.http.ResponseCookie.from(COOKIE, id + "." + token)
                .httpOnly(true).secure(request.servletRequest().isSecure()).sameSite("Strict").path("/punch").maxAge(90L * 24 * 3600).build();
        return ServerResponse.status(HttpStatus.SEE_OTHER).location(URI.create("/punch")).header("Set-Cookie", cookie.toString())
                .header("Cache-Control", "no-store").build();
    }

    ServerResponse reserve(ServerRequest request) {
        var c = credential(request.servletRequest());
        String qr = param(request, "qr");
        if (c == null || qr == null || !tokens.validateFormat(qr)) return denied();
        var r = service.reserve(c.terminalId(), c.token(), qr);
        if (r == null) return denied();
        return json(HttpStatus.OK, Map.of("status", "RESERVED", "requestId", r.requestId(), "version", r.version()));
    }

    ServerResponse punch(ServerRequest request) {
        var c = credential(request.servletRequest());
        String qr = param(request, "qr"), id = param(request, "requestId"), version = param(request, "version");
        if (c == null || qr == null || id == null || version == null || !tokens.validateFormat(qr) || !version.matches("[0-9]{1,18}")) return denied();
        return display(c, service.execute(c.terminalId(), c.token(), id, qr, Long.parseLong(version)));
    }

    /** The single read-only confirmation after a lost or unclear punch response. It never executes. */
    ServerResponse result(ServerRequest request) {
        var c = credential(request.servletRequest());
        String qr = param(request, "qr"), id = param(request, "requestId");
        if (c == null || qr == null || id == null || !tokens.validateFormat(qr)) return denied();
        return display(c, service.lookup(c.terminalId(), c.token(), id, qr));
    }

    private ServerResponse display(Credential c, QrGuardService.Display d) {
        if (d == null) return viewJson(HttpStatus.CONFLICT, "UNCONFIRMED", presentation.fromLookup(null), false);
        boolean ack = d.receipt() != null;
        if (ack) receipts.put(c.terminalId(), d.receipt()); else receipts.remove(c.terminalId());
        return viewJson(HttpStatus.OK, "RESULT",
                presentation.fromLookup(new LookupResult(LookupState.FOUND, d.result())), ack);
    }

    private static ServerResponse viewJson(HttpStatus status, String state, QrWebPresentation.PunchView v, boolean ack) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("heading", v.heading()); view.put("name", v.name()); view.put("time", v.time()); view.put("message", v.message());
        return json(status, Map.of("status", state, "view", view, "ack", ack));
    }

    ServerResponse ack(ServerRequest request) {
        var c = credential(request.servletRequest());
        if (c == null) return denied();
        var receipt = receipts.get(c.terminalId());
        if (receipt == null || !service.acknowledge(c.terminalId(), c.token(), receipt)) return json(HttpStatus.CONFLICT, Map.of("status", "NOT_ACKNOWLEDGED"));
        receipts.remove(c.terminalId(), receipt);
        return json(HttpStatus.OK, Map.of("status", "READY"));
    }
}
