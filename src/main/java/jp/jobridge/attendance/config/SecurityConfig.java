package jp.jobridge.attendance.config;

import java.time.Clock;
import java.util.Set;
import jakarta.servlet.SessionTrackingMode;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.repository.StaffManagementRepository;
import jp.jobridge.attendance.repository.UserRepository;
import jp.jobridge.attendance.repository.ScheduleRepository;
import jp.jobridge.attendance.repository.AttendanceRepository;
import jp.jobridge.attendance.repository.AttendanceQueryRepository;
import jp.jobridge.attendance.repository.ReportRepository;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.service.operations.OperationsService;
import jp.jobridge.attendance.service.AttendanceQueryService;
import jp.jobridge.attendance.service.ReportQueryService;
import jp.jobridge.attendance.service.AttendanceService;
import jp.jobridge.attendance.service.ScheduleService;
import jp.jobridge.attendance.service.UserService;
import jp.jobridge.attendance.service.StaffManagementService;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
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

    @Bean AuthenticationAdmissionControl authenticationAdmissionControl(ObjectProvider<AuthenticationStateRepository> state,
            Clock clock) {
        return new AuthenticationAdmissionControl(clock, event -> {
            try {
                var repository = state.getIfAvailable();
                if (repository == null) {
                    // Existing DB-free diagnostic only; not a successful persistent audit.
                    System.getLogger(AuthenticationAdmissionControl.class.getName())
                            .log(System.Logger.Level.WARNING, event.toString());
                    return;
                }
                var outcome = repository.recordAdmissionAudit(event.time(), event.rateLimit(), event.busy());
                if (outcome != AuthenticationStateRepository.Outcome.SUCCESS)
                    throw new IllegalStateException("AUTH_ADMISSION_AUDIT_NOT_CONFIRMED");
            } catch (RuntimeException failure) {
                System.getLogger(AuthenticationAdmissionControl.class.getName())
                        .log(System.Logger.Level.WARNING, "AUTH_ADMISSION_AUDIT_NOT_CONFIRMED");
                throw new IllegalStateException("AUTH_ADMISSION_AUDIT_NOT_CONFIRMED");
            }
        });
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

    @Bean StaffManagementService staffManagementService(ObjectProvider<StaffManagementRepository> repository,
            PasswordHashService hashes, AuthenticationAdmissionControl admission, Clock clock) {
        return new StaffManagementService(repository.getIfAvailable(), hashes, admission, clock);
    }

    private static AuthorizationManager<RequestAuthorizationContext> staffManagementAccess(StaffManagementService service, Permission permission) {
        var policy = new PermissionAuthorizationManager(permission);
        return (authentication, context) -> service.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
    }

    // No concrete UserRepository or DB connection is registered here.
    @Bean UserService userService(ObjectProvider<UserRepository> repository, SessionService sessions, Clock clock) {
        return new UserService(repository.getIfAvailable(), sessions, clock);
    }

    private static AuthorizationManager<RequestAuthorizationContext> userManagementAccess(UserService service) {
        var policy = new PermissionAuthorizationManager(Permission.MANAGE_USERS);
        return (authentication, context) -> service.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
    }

    /** PORTFOLIO DEMO: QR issue / reissue in the browser needs the same permission as user management AND a registered issuer (absent in normal start-up, so denied). */
    private static AuthorizationManager<RequestAuthorizationContext> qrIssueAccess(UserService service, ObjectProvider<jp.jobridge.attendance.service.QrCredentialIssuer> issuer) {
        var policy = new PermissionAuthorizationManager(Permission.MANAGE_USERS);
        return (authentication, context) -> {
            var qr = issuer.getIfAvailable();
            return service.available() && qr != null && qr.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
        };
    }

    // No concrete ScheduleRepository or DB connection is registered here.
    @Bean ScheduleService scheduleService(ObjectProvider<ScheduleRepository> repository, SessionService sessions, Clock clock) {
        return new ScheduleService(repository.getIfAvailable(), sessions, clock);
    }
    private static AuthorizationManager<RequestAuthorizationContext> scheduleManagementAccess(ScheduleService service) {
        var policy = new PermissionAuthorizationManager(Permission.MANAGE_SCHEDULES);
        return (authentication, context) -> service.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
    }

    // No concrete AttendanceRepository or DB connection is registered here.
    @Bean AttendanceService attendanceService(ObjectProvider<AttendanceRepository> repository, SessionService sessions, Clock clock) {
        return new AttendanceService(repository.getIfAvailable(), sessions, clock);
    }
    private static AuthorizationManager<RequestAuthorizationContext> attendanceAccess(AttendanceService service, Permission permission) {
        var policy = new PermissionAuthorizationManager(permission);
        return (authentication, context) -> service.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
    }

    // Read-only query contract; no concrete DB bean or fallback.
    @Bean AttendanceQueryService attendanceQueryService(ObjectProvider<AttendanceQueryRepository> repository, SessionService sessions, Clock clock) {
        return new AttendanceQueryService(repository.getIfAvailable(), sessions, clock);
    }
    private static AuthorizationManager<RequestAuthorizationContext> queryAccess(AttendanceQueryService service) {
        var policy = new PermissionAuthorizationManager(Permission.VIEW_ATTENDANCE);
        return (authentication, context) -> service.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
    }

    // DB-free report contract only: no concrete repository or fallback binding.
    @Bean ReportQueryService reportQueryService(ObjectProvider<ReportRepository> repository, SessionService sessions, Clock clock) {
        return new ReportQueryService(repository.getIfAvailable(), sessions, clock);
    }
    private static AuthorizationManager<RequestAuthorizationContext> reportAccess(ReportQueryService service) {
        var policy = new PermissionAuthorizationManager(Permission.VIEW_REPORTS);
        return (authentication, context) -> service.available() ? policy.authorize(authentication, context) : new AuthorizationDecision(false);
    }
    // Shared static script: one of the two independently available read features must allow it.
    private static AuthorizationManager<RequestAuthorizationContext> pollingScriptAccess(AttendanceQueryService query, ReportQueryService report, OperationsService operations) {
        var attendance = queryAccess(query);
        var reports = reportAccess(report);
        var operationsPermission = new PermissionAuthorizationManager(Permission.VIEW_BACKUPS);
        return (authentication, context) -> {
            var decision = attendance.authorize(authentication, context);
            if (decision != null && decision.isGranted()) return decision;
            var reportDecision = reports.authorize(authentication, context);
            if (reportDecision != null && reportDecision.isGranted()) return reportDecision;
            return operations.readAvailable() ? operationsPermission.authorize(authentication, context) : reportDecision;
        };
    }

    // Approved IMP-08 MVC candidate: no concrete repository, persistent admission or scheduler.
    @Bean OperationsService operationsService(ObjectProvider<OperationsReadRepository> read,
            ObjectProvider<SettingsRepository> write, SessionService sessions, Clock clock) {
        return new OperationsService(read.getIfAvailable(),write.getIfAvailable(),sessions,clock);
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
            HttpSessionCsrfTokenRepository csrfTokens, StaffManagementService management, UserService users, ScheduleService schedules, AttendanceService attendance, AttendanceQueryService query, ReportQueryService report, OperationsService operations, ObjectProvider<jp.jobridge.attendance.service.QrCredentialIssuer> qrIssuer) {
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
                        .requestMatchers(HttpMethod.GET, "/admin/staff").access(staffManagementAccess(management, Permission.LIST_STAFF))
                        .requestMatchers(HttpMethod.GET, "/admin/staff/new").access(staffManagementAccess(management, Permission.CREATE_STAFF))
                        .requestMatchers(HttpMethod.GET, "/admin/staff/edit").access(staffManagementAccess(management, Permission.EDIT_STAFF))
                        .requestMatchers(HttpMethod.POST, "/admin/staff/create").access(staffManagementAccess(management, Permission.CREATE_STAFF))
                        .requestMatchers(HttpMethod.POST, "/admin/staff/name", "/admin/staff/role").access(staffManagementAccess(management, Permission.EDIT_STAFF))
                        .requestMatchers(HttpMethod.POST, "/admin/staff/deactivate").access(staffManagementAccess(management, Permission.DEACTIVATE_STAFF))
                        .requestMatchers(HttpMethod.POST, "/admin/staff/reactivate").access(staffManagementAccess(management, Permission.REACTIVATE_STAFF))
                        .requestMatchers(HttpMethod.POST, "/admin/staff/reset-password").access(staffManagementAccess(management, Permission.RESET_STAFF_PASSWORD))
                        .requestMatchers(HttpMethod.GET, "/users", "/users/new", "/users/{id:[0-9]+}", "/users/{id:[0-9]+}/edit").access(userManagementAccess(users))
                        .requestMatchers(HttpMethod.POST, "/users", "/users/{id:[0-9]+}").access(userManagementAccess(users))
                        .requestMatchers(HttpMethod.GET, "/users/{id:[0-9]+}/qr").access(qrIssueAccess(users, qrIssuer))
                        .requestMatchers(HttpMethod.POST, "/users/{id:[0-9]+}/qr").access(qrIssueAccess(users, qrIssuer))
                        .requestMatchers(HttpMethod.GET, "/schedules", "/schedules/daily").access(scheduleManagementAccess(schedules))
                        .requestMatchers(HttpMethod.POST, "/schedules", "/schedules/{id:[0-9]+}", "/schedules/daily", "/schedules/daily/{id:[0-9]+}").access(scheduleManagementAccess(schedules))
                        .requestMatchers(HttpMethod.GET, "/dashboard", "/dashboard/data", "/attendance", "/attendance/data").access(queryAccess(query))
                        .requestMatchers(HttpMethod.GET, "/reports/monthly", "/reports/daily").access(reportAccess(report))
                        .requestMatchers(HttpMethod.GET, "/js/attendance-polling.js").access(pollingScriptAccess(query, report, operations))
                        .requestMatchers(HttpMethod.GET, "/attendance/{id:[0-9]+}").access(attendanceAccess(attendance, Permission.VIEW_ATTENDANCE))
                        .requestMatchers(HttpMethod.GET, "/attendance/new").access(attendanceAccess(attendance, Permission.REGISTER_ATTENDANCE))
                        .requestMatchers(HttpMethod.GET, "/attendance/{id:[0-9]+}/edit").access(attendanceAccess(attendance, Permission.EDIT_ATTENDANCE))
                        .requestMatchers(HttpMethod.GET, "/attendance/{id:[0-9]+}/history").access(attendanceAccess(attendance, Permission.VIEW_ATTENDANCE_HISTORY))
                        .requestMatchers(HttpMethod.GET, "/attendance/deleted").access(attendanceAccess(attendance, Permission.RESTORE_ATTENDANCE))
                        .requestMatchers(HttpMethod.POST, "/attendance").access(attendanceAccess(attendance, Permission.REGISTER_ATTENDANCE))
                        .requestMatchers(HttpMethod.POST, "/attendance/{id:[0-9]+}").access(attendanceAccess(attendance, Permission.EDIT_ATTENDANCE))
                        .requestMatchers(HttpMethod.POST, "/attendance/{id:[0-9]+}/delete").access(attendanceAccess(attendance, Permission.DELETE_ATTENDANCE))
                        .requestMatchers(HttpMethod.POST, "/attendance/{id:[0-9]+}/restore").access(attendanceAccess(attendance, Permission.RESTORE_ATTENDANCE))
                        .requestMatchers(HttpMethod.GET, "/admin/settings").access(new PermissionAuthorizationManager(Permission.MANAGE_SETTINGS))
                        .requestMatchers(HttpMethod.POST, "/admin/settings").access(new PermissionAuthorizationManager(Permission.MANAGE_SETTINGS))
                        .requestMatchers(HttpMethod.GET, "/admin/logs").access(new PermissionAuthorizationManager(Permission.VIEW_OPERATION_LOGS))
                        .requestMatchers(HttpMethod.GET, "/backups").access(new PermissionAuthorizationManager(Permission.VIEW_BACKUPS))
                        .requestMatchers(HttpMethod.POST, "/backups/run").access(new PermissionAuthorizationManager(Permission.MANUAL_BACKUP))
                        .anyRequest().denyAll());
        return http.build();
    }
}
