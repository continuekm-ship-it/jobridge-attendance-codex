package jp.jobridge.attendance.config;

import java.time.Clock;
import jp.jobridge.attendance.service.QrGuardService;
import org.springframework.context.annotation.Bean;

/** QR-IMPL18 (candidate, unwired): registers every JDBC repository built so far, over one {@link ValidatingDataSource} and the {@link LocalIntegrationFacts}.
 * EXPLICIT REGISTRATION ONLY: no stereotype, not component-scanned, not imported by the application. A separately approved local-integration entry
 * would @Import this class (and {@link QrTerminalWebConfiguration}) and provide the DataSource (whose approved-operation set is {@link LocalIntegrationCatalog}),
 * Clock and facts beans. QR-IMPL20 adds the terminal and QR-credential JDBC repositories (they only persist a READY plan; there is no management screen). Not provided here: backup execution, which stays unavailable.
 * The staff repository is one bean serving the staff, authentication-state and staff-management contracts. */
final class LocalIntegrationConfiguration {
    @Bean StaffJdbcRepository localStaffRepository(ValidatingDataSource source, Clock clock) { return new StaffJdbcRepository(source, clock); }
    @Bean UserJdbcRepository localUserRepository(ValidatingDataSource source, Clock clock) { return new UserJdbcRepository(source, clock); }
    @Bean ScheduleJdbcRepository localScheduleRepository(ValidatingDataSource source, Clock clock) { return new ScheduleJdbcRepository(source, clock); }
    @Bean AttendanceJdbcRepository localAttendanceRepository(ValidatingDataSource source, Clock clock) { return new AttendanceJdbcRepository(source, clock); }
    @Bean AttendanceQueryJdbcRepository localAttendanceQueryRepository(ValidatingDataSource source) { return new AttendanceQueryJdbcRepository(source); }
    @Bean ReportJdbcRepository localReportRepository(ValidatingDataSource source) { return new ReportJdbcRepository(source); }
    @Bean SettingsJdbcRepository localSettingsRepository(ValidatingDataSource source, Clock clock) { return new SettingsJdbcRepository(source, clock); }
    @Bean OperationsReadJdbcRepository localOperationsReadRepository(ValidatingDataSource source, LocalIntegrationFacts facts) {
        return new OperationsReadJdbcRepository(source, facts.trustedTime());
    }
    @Bean TerminalJdbcRepository localTerminalRepository(ValidatingDataSource source, Clock clock) { return new TerminalJdbcRepository(source, clock); }
    @Bean QrCredentialJdbcRepository localQrCredentialRepository(ValidatingDataSource source, Clock clock) { return new QrCredentialJdbcRepository(source, clock); }
    @Bean jp.jobridge.attendance.service.QrCredentialIssuer localQrCredentialIssuer(ValidatingDataSource source, Clock clock, QrCredentialJdbcRepository repository) { return new QrCredentialIssuerJdbc(source, clock, repository); }
    @Bean QrServerGuardTrust localQrGuardTrust(LocalIntegrationFacts facts) { return new QrServerGuardTrust(facts.key(), facts.safety(), facts.reconcileAdmin()); }
    @Bean QrGuardJdbcRepository localQrGuardRepository(ValidatingDataSource source, Clock clock, QrServerGuardTrust trust) { return new QrGuardJdbcRepository(source, clock, trust); }
    @Bean QrGuardService localQrGuardService(QrGuardJdbcRepository repository) { return new QrGuardService(repository); }
}
