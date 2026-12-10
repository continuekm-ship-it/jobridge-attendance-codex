package jp.jobridge.attendance.config;

import java.time.Clock;
import java.util.Set;
import jakarta.servlet.SessionTrackingMode;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.Permission;
import jp.jobridge.attendance.security.PermissionAuthorizationManager;
import jp.jobridge.attendance.security.SessionValidationFilter;
import jp.jobridge.attendance.security.StaffAuthenticationProvider;
import jp.jobridge.attendance.security.UnknownLoginAttemptTracker;
import jp.jobridge.attendance.service.AuthenticationService;
import jp.jobridge.attendance.service.PasswordChangeService;
import jp.jobridge.attendance.service.SessionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {
    @Bean PasswordHashService passwordHashService() { return new PasswordHashService(); }

    @Bean AuthenticationAdmissionControl authenticationAdmissionControl() {
        return new AuthenticationAdmissionControl();
    }

    @Bean AuthenticationService authenticationService(ObjectProvider<StaffRepository> staff,
            ObjectProvider<AuthenticationStateRepository> state, PasswordHashService hashes,
            AuthenticationAdmissionControl admission, Clock clock) {
        return new AuthenticationService(staff.getIfAvailable(), state.getIfAvailable(),
                hashes, admission, new UnknownLoginAttemptTracker(), clock);
    }

    @Bean StaffAuthenticationProvider staffAuthenticationProvider(AuthenticationService service) {
        return new StaffAuthenticationProvider(service);
    }

    @Bean PasswordChangeService passwordChangeService(ObjectProvider<StaffRepository> staff,
            ObjectProvider<AuthenticationStateRepository> state, PasswordHashService hashes,
            AuthenticationAdmissionControl admission, Clock clock) {
        return new PasswordChangeService(staff.getIfAvailable(), state.getIfAvailable(), hashes, admission, clock);
    }

    @Bean SessionService sessionService(ObjectProvider<StaffRepository> staff, Clock clock) {
        return new SessionService(staff.getIfAvailable(), clock);
    }

    @Bean HttpSessionSecurityContextRepository staffSecurityContexts() {
        var repository = new HttpSessionSecurityContextRepository();
        repository.setDisableUrlRewriting(true);
        return repository;
    }

    @Bean HttpSessionCsrfTokenRepository staffCsrfTokens() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean ServletContextInitializer staffSessionCookies() {
        return context -> {
            context.setSessionTrackingModes(Set.of(SessionTrackingMode.COOKIE));
            var cookie = context.getSessionCookieConfig();
            cookie.setHttpOnly(true);
            cookie.setAttribute("SameSite", "Lax");
        };
    }

    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @Bean SecurityFilterChain staffSecurity(HttpSecurity http, StaffAuthenticationProvider provider,
            SessionService sessions, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository csrfTokens) {
        http.authenticationProvider(provider)
                .securityContext(config -> config.securityContextRepository(contexts).requireExplicitSave(true))
                .csrf(config -> config.csrfTokenRepository(csrfTokens))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .rememberMe(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .exceptionHandling(config -> config
                        .authenticationEntryPoint((request, response, failure) -> {
                            if (request.getMethod().equals("GET") && request.getServletPath().equals("/password")) {
                                response.setStatus(303);
                                response.setHeader("Location", request.getContextPath() + "/login");
                            } else response.setStatus(401);
                        })
                        .accessDeniedHandler((request, response, failure) -> response.setStatus(403)))
                .addFilterBefore(new SessionValidationFilter(sessions), AuthorizationFilter.class)
                .authorizeHttpRequests(rules -> rules
                        .requestMatchers(HttpMethod.GET, "/login").access(new PermissionAuthorizationManager(Permission.LOGIN))
                        .requestMatchers(HttpMethod.POST, "/login").access(new PermissionAuthorizationManager(Permission.LOGIN))
                        .requestMatchers(HttpMethod.POST, "/logout").access(new PermissionAuthorizationManager(Permission.LOGOUT))
                        .requestMatchers(HttpMethod.GET, "/password").access(new PermissionAuthorizationManager(Permission.CHANGE_OWN_PASSWORD))
                        .requestMatchers(HttpMethod.POST, "/password").access(new PermissionAuthorizationManager(Permission.CHANGE_OWN_PASSWORD))
                        .requestMatchers(HttpMethod.GET, "/session/status").access(new PermissionAuthorizationManager(Permission.SESSION_STATUS))
                        .requestMatchers(HttpMethod.POST, "/session/continue").access(new PermissionAuthorizationManager(Permission.SESSION_CONTINUE))
                        .anyRequest().denyAll());
        return http.build();
    }
}
