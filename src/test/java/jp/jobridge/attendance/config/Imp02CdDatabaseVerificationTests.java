package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(12)
class Imp02CdDatabaseVerificationTests {
    private static final String URL = "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_cd_it";

    @Test
    void verifyUsesIndependentIdentityAndRejectsAppSqlBeforePreparingIt() throws Exception {
        var jdbc = verifier();
        try (var source = DatabaseConnectionFactory.prepareImp02CdVerifier("verify-fixture", jdbc.driver);
                var connection = source.getConnection()) {
            for (String sql : new String[]{StaffJdbcSql.BY_LOGIN, StaffManagementSql.INSERT,
                    StaffManagementSql.BOOTSTRAP_AUDIT, "SELECT password_hash FROM staff"}) {
                assertThrows(SQLFeatureNotSupportedException.class, () -> connection.prepareStatement(sql));
            }
        }
        verify(jdbc.fixture.connection, never()).prepareStatement(anyString());
        assertTrue(jdbc.closed.get());
    }

    @Test
    void verifyReadsOnlyTheFixtureProjectionAndBoundedAuditRange() throws Exception {
        var jdbc = verifier();
        var rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(true, false);
        when(rows.getLong(1)).thenReturn(804L);
        when(rows.getString(2)).thenReturn("cd-run9-worker");
        when(rows.getString(3)).thenReturn("Fixture Worker");
        when(rows.getString(4)).thenReturn("STAFF");
        when(rows.getLong(5)).thenReturn(1L);
        when(rows.getLong(9)).thenReturn(3L);
        when(rows.getLong(10)).thenReturn(7L);
        var find = jdbc.query(DatabaseConnectionFactory.CD_VERIFY_STAFF, rows);
        var auditRows = mock(ResultSet.class);
        when(auditRows.next()).thenReturn(true, false);
        when(auditRows.getLong(1)).thenReturn(34L);
        when(auditRows.getString(2)).thenReturn("LOGIN");
        when(auditRows.getString(3)).thenReturn("FAILURE");
        when(auditRows.getString(4)).thenReturn("LOCKED");
        var audit = jdbc.query(DatabaseConnectionFactory.CD_VERIFY_AUDIT, auditRows);
        try (var verification = new Imp02CdDatabaseVerification("verify-fixture", jdbc.driver)) {
            var staff = verification.find("cd-run9-worker").orElseThrow();
            assertEquals(804, staff.id());
            assertEquals(7, staff.version());
            assertEquals(3, staff.authVersion());
            assertEquals("LOCKED", verification.auditAfter(33, 804, 610).getFirst().reason());
        }
        verify(find).setString(1, "cd-run9-worker");
        verify(audit).setLong(1, 33);
        verify(audit).setString(2, "804");
        verify(audit).setLong(3, 610);
        verify(rows, never()).getString("password_hash");
        assertTrue(jdbc.closed.get());
    }

    @Test
    void verifyRejectsAppAccountAtPhysicalAuthentication() throws Exception {
        var jdbc = verifier();
        when(jdbc.fixture.rows.getString(4)).thenReturn("jobridge_cd_it_app@localhost");
        try (var verification = new Imp02CdDatabaseVerification("verify-fixture", jdbc.driver)) {
            assertThrows(java.sql.SQLException.class, verification::checkConnection);
        }
        verify(jdbc.fixture.connection, never()).prepareStatement(anyString());
        assertTrue(jdbc.closed.get());
    }

    @Test
    void occupiedSchemaStopsTheBusinessSequenceBeforeAnAppConnectionIsRequested() throws Exception {
        var jdbc = verifier();
        var app = mock(java.sql.Driver.class);
        var occupied = mock(ResultSet.class);
        when(occupied.next()).thenReturn(true, false);
        when(occupied.getLong(1)).thenReturn(1L);
        jdbc.query(DatabaseConnectionFactory.CD_VERIFY_STAFF_COUNT, occupied);
        var events = new ArrayList<String>();
        try (var verification = new Imp02CdDatabaseVerification("verify-fixture", jdbc.driver)) {
            assertThrows(java.sql.SQLException.class,
                    () -> Imp02CdDatabaseCases.execute(app, "app-fixture", verification, "run9", events::add));
        }
        assertEquals(List.of("RUN_ID=run9 PHASE=BOOTSTRAP START", "RUN_ID=run9 PHASE=BOOTSTRAP STOPPED"), events);
        verifyNoInteractions(app);
        assertTrue(jdbc.closed.get());
    }

    private static Imp02CdDatabaseEntryTests.Jdbc verifier() throws Exception {
        var jdbc = new Imp02CdDatabaseEntryTests.Jdbc();
        when(jdbc.fixture.rows.getString(4)).thenReturn("jobridge_cd_it_verify@localhost");
        when(jdbc.driver.connect(eq(URL), any())).thenAnswer(call -> {
            Properties properties = call.getArgument(1);
            assertEquals("jobridge_cd_it_verify", properties.getProperty("user"));
            assertEquals("verify-fixture", properties.getProperty("password"));
            return jdbc.fixture.connection;
        });
        return jdbc;
    }
}
