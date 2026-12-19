package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import java.lang.annotation.Annotation;
import java.time.Clock;
import jp.jobridge.attendance.repository.*;
import jp.jobridge.attendance.repository.operations.OperationsReadRepository;
import jp.jobridge.attendance.repository.operations.SettingsRepository;
import jp.jobridge.attendance.service.QrGuardService;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** DB-free: the wiring candidate registers every repository contract exactly once over a mocked DataSource, needs explicit facts, and is not auto-discoverable. */
class LocalIntegrationConfigurationTests {
    private AnnotationConfigApplicationContext context(boolean withFacts) {
        var c = new AnnotationConfigApplicationContext();
        c.registerBean("clock", Clock.class, Clock::systemUTC);
        c.registerBean("source", ValidatingDataSource.class, () -> mock(ValidatingDataSource.class));
        if (withFacts) c.registerBean("facts", LocalIntegrationFacts.class, () -> new LocalIntegrationFacts(null, null, null, null));
        c.register(LocalIntegrationConfiguration.class);
        return c;
    }
    @Test void everyRepositoryContractHasExactlyOneImplementation() {
        try (var c = context(true)) {
            c.refresh();
            for (Class<?> type : new Class<?>[] {StaffRepository.class, AuthenticationStateRepository.class, StaffManagementRepository.class, UserRepository.class,
                    ScheduleRepository.class, AttendanceRepository.class, AttendanceQueryRepository.class, ReportRepository.class, SettingsRepository.class,
                    OperationsReadRepository.class, QrGuardRepository.class})
                assertEquals(1, c.getBeansOfType(type).size(), type.getSimpleName());
            assertEquals(1, c.getBeansOfType(QrGuardService.class).size());
            assertEquals(1, c.getBeansOfType(TerminalRepository.class).size());
            assertEquals(1, c.getBeansOfType(QrCredentialRepository.class).size());
        }
    }
    @Test void withoutExplicitFactsTheWiringCannotStart() {
        try (var c = context(false)) { assertThrows(RuntimeException.class, c::refresh); }
    }
    @Test void notDiscoverableAndFactsAreRedacted() {
        for (Class<?> k : new Class<?>[] {LocalIntegrationConfiguration.class, LocalIntegrationFacts.class, LocalIntegrationCatalog.class})
            for (Annotation a : k.getAnnotations()) {
                String n = a.annotationType().getName();
                assertFalse(n.startsWith("org.springframework.stereotype") || n.equals("org.springframework.context.annotation.Configuration")
                        || n.equals("org.springframework.boot.autoconfigure.SpringBootApplication"), k.getSimpleName() + " " + n);
            }
        assertEquals("LocalIntegrationFacts[REDACTED]", new LocalIntegrationFacts(null, null, null, null).toString());
    }
}
