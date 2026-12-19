package jp.jobridge.attendance.config;

import jp.jobridge.attendance.service.QrGuardService;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/** QR-IMPL09. EXPLICIT REGISTRATION ONLY: deliberately not annotated for component scanning and not imported by the
 * application, so the default application keeps every /punch URL denied (QrWebTests). Enabling it later is a separately
 * approved one-line @Import together with a QrGuardService bean. This class owns no secret, SQL, or DB access. */
final class QrTerminalWebConfiguration {

    @Bean QrTerminalWebHandler qrTerminalWebHandler(QrGuardService service) { return new QrTerminalWebHandler(service); }

    @Bean RouterFunction<ServerResponse> qrTerminalRoutes(QrTerminalWebHandler h) {
        return RouterFunctions.route()
                .GET("/punch", h::page)
                .POST("/punch/enroll", h::enroll)
                .POST("/punch/request-id", h::reserve)
                .POST("/punch/result", h::result)
                .POST("/punch/ack", h::ack)
                .POST("/punch", h::punch)
                .build();
    }

    /** Only /punch/**. The terminal is authenticated by QrGuardService on every call, so HTTP-level access is permitAll;
     * everything else (CSRF, no-store, session cookie for the CSRF token) is enforced here. */
    @Bean @Order(1) SecurityFilterChain qrTerminalSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/punch", "/punch/**")
                .csrf(config -> config.csrfTokenRepository(new HttpSessionCsrfTokenRepository()))
                .httpBasic(AbstractHttpConfigurer::disable).formLogin(AbstractHttpConfigurer::disable)
                .rememberMe(AbstractHttpConfigurer::disable).logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable).cors(AbstractHttpConfigurer::disable)
                .exceptionHandling(config -> config.accessDeniedHandler((request, response, failure) -> response.setStatus(403)))
                .addFilterAfter(new QrRequestCsrfFact.Filter(), CsrfFilter.class)
                .authorizeHttpRequests(rules -> rules.anyRequest().permitAll());
        return http.build();
    }
}
