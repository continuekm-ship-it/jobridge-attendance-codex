package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Driver;
import org.junit.jupiter.api.Test;

/** QR-IMPL21 DB-free: the local-integration target is one fixed constant set, distinct from every other approved target, and the pool factory refuses incomplete input. */
class LocalIntegrationTargetTests {
    @Test void targetIsFixedLoopbackNotRootNotAnotherApprovedTarget() {
        assertEquals("jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_local_it", LocalIntegrationTarget.URL);
        assertTrue(LocalIntegrationTarget.URL.endsWith("/" + LocalIntegrationTarget.SCHEMA));
        assertNotEquals("root", LocalIntegrationTarget.APP); assertNotEquals(LocalIntegrationTarget.APP, LocalIntegrationTarget.ADMIN);
        assertNotEquals(DatabaseConnectionValidator.CD_URL, LocalIntegrationTarget.URL);
        assertNotEquals(DatabaseConnectionValidator.CD_APP, LocalIntegrationTarget.APP);
        assertNotEquals("jobridge_attendance_app_it", LocalIntegrationTarget.SCHEMA);
        assertEquals(15, LocalIntegrationTarget.TABLES); assertEquals(144, LocalIntegrationTarget.COLUMNS);
    }
    @Test void expectedSessionMatchesTheApprovedServerAndIsNotACdTarget() {
        var e = LocalIntegrationTarget.expected();
        var cd = DatabaseSessionValidator.cdExpected(false);
        assertEquals(cd.version(), e.version()); assertEquals(cd.dataDirectory(), e.dataDirectory()); assertEquals(cd.sqlModes(), e.sqlModes());
        assertEquals(DatabaseEnvironment.HOME, e.environment());
        assertEquals(LocalIntegrationTarget.APP + "@localhost", e.account()); assertEquals(LocalIntegrationTarget.SCHEMA, e.schema());
        assertNotEquals(cd, e);
    }
    @Test void poolFactoryRefusesIncompleteInputBeforeAnyConnection() {
        var driver = mock(Driver.class);
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionFactory.prepareLocalIntegrationPool(null, driver));
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionFactory.prepareLocalIntegrationPool("  ", driver));
        assertThrows(DatabaseSessionValidator.Rejected.class, () -> DatabaseConnectionFactory.prepareLocalIntegrationPool("x", null));
        verifyNoInteractions(driver);
    }
    @Test void poolIsLazyAndClosesWithoutConnecting() throws Exception {
        var driver = mock(Driver.class);
        try (var pool = DatabaseConnectionFactory.prepareLocalIntegrationPool("not-a-real-password", driver)) { assertNotNull(pool); }
        verify(driver, never()).connect(anyString(), any());
    }
    @Test void applicationCatalogStaysEmptyAndTheDefaultContextStillRefusesProfiles() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((java.util.Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
        var env = new org.springframework.mock.env.MockEnvironment(); env.setActiveProfiles("local");
        assertThrows(DatabaseConnectionValidator.Rejected.class, () -> DatabaseConnectionFactory.requireDatabaseFree(env));
    }
}
