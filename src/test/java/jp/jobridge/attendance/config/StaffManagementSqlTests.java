package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StaffManagementSqlTests {
    @Test void dedicatedCatalogsRejectUnapprovedBindingsBeforeDriverCalls() throws Exception {
        var raw = mock(Connection.class);
        var loan = mock(ValidatingDataSource.Loan.class);
        var driverStatement = mock(PreparedStatement.class);
        when(raw.prepareStatement(anyString())).thenReturn(driverStatement);
        try (var lookup = StaffManagementSql.imp02CdBusinessCatalog().prepare(raw, StaffJdbcSql.BY_ID, loan);
                var insert = StaffManagementSql.imp02CdBootstrapCatalog().prepare(raw, StaffManagementSql.INSERT, loan)) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> lookup.setInt(1, 2));
            assertThrows(SQLFeatureNotSupportedException.class, () -> lookup.setLong(1, 0));
            assertThrows(SQLFeatureNotSupportedException.class, () -> lookup.setLong(2, 2));
            assertThrows(SQLFeatureNotSupportedException.class, lookup::executeQuery);
            assertThrows(SQLFeatureNotSupportedException.class, () -> insert.setString(4, "STAFF"));
            assertThrows(SQLFeatureNotSupportedException.class, insert::executeUpdate);
            insert.setString(4, "ADMIN");
        }
        verify(driverStatement).setString(4, "ADMIN");
        verify(driverStatement, never()).setInt(anyInt(), anyInt());
        verify(driverStatement, never()).setLong(anyInt(), anyLong());
        verify(driverStatement, never()).executeQuery();
        verify(driverStatement, never()).executeUpdate();
    }

    @Test void dedicatedCatalogsAdmitOnlyTheirFixedTemplates() throws Exception {
        var raw = mock(Connection.class);
        var loan = mock(ValidatingDataSource.Loan.class);
        when(raw.prepareStatement(anyString())).thenReturn(mock(PreparedStatement.class));
        var business = StaffManagementSql.imp02CdBusinessCatalog();
        var bootstrap = StaffManagementSql.imp02CdBootstrapCatalog();
        var bootstrapSql = Set.of(StaffManagementSql.LOCK_ALL, StaffManagementSql.LOCK_LOGIN,
                StaffManagementSql.INSERT, StaffManagementSql.BOOTSTRAP_AUDIT);
        var candidates = StaffManagementSql.combinedTemplates().keySet();
        assertEquals(31, candidates.size());
        for (String sql : candidates) {
            assertThrows(SQLFeatureNotSupportedException.class,
                    () -> ApprovedJdbcOperations.APPLICATION.prepare(raw, sql, loan));
            if (StaffManagementSql.BOOTSTRAP_AUDIT.equals(sql)) {
                assertThrows(SQLFeatureNotSupportedException.class, () -> business.prepare(raw, sql, loan));
            } else {
                assertNotNull(business.prepare(raw, sql, loan));
            }
            if (bootstrapSql.contains(sql)) {
                assertNotNull(bootstrap.prepare(raw, sql, loan));
            } else {
                assertThrows(SQLFeatureNotSupportedException.class, () -> bootstrap.prepare(raw, sql, loan));
            }
        }
        for (var catalog : List.of(business, bootstrap)) {
            assertThrows(SQLFeatureNotSupportedException.class, () -> catalog.prepare(raw, "SELECT 1", loan));
            assertThrows(SQLFeatureNotSupportedException.class,
                    () -> catalog.prepare(raw, StaffManagementSql.LOCK_ALL + " ", loan));
        }
    }

    @Test void candidateCatalogDoesNotRegisterApplicationSql() throws Exception {
        var connection=mock(Connection.class); var loan=mock(ValidatingDataSource.Loan.class);
        for(String sql:StaffManagementSql.templates().keySet()) assertThrows(SQLFeatureNotSupportedException.class,()->ApprovedJdbcOperations.APPLICATION.prepare(connection,sql,loan));
        verifyNoInteractions(connection,loan); assertEquals(18,StaffJdbcSql.templates().size()); assertEquals(15,StaffManagementSql.templates().size());
        var combined=StaffManagementSql.combinedTemplates();
        assertEquals(31,combined.size());
        var expected=new java.util.HashSet<>(StaffJdbcSql.templates().keySet());
        expected.addAll(StaffManagementSql.templates().keySet());
        assertEquals(expected,combined.keySet());
        for(String sql:List.of(StaffManagementSql.SUCCESS,StaffManagementSql.withAddress(StaffManagementSql.SUCCESS))) {
            var auth=StaffJdbcSql.templates().get(sql); var management=StaffManagementSql.templates().get(sql);
            var params=combined.get(sql);
            assertEquals(auth.size(),params.size());
            assertEquals(management.size(),params.size());
            for(String operation:List.of("LOGIN","PASSWORD_CHANGE","STAFF_CREATE","STAFF_RENAME","STAFF_CHANGE_ROLE","STAFF_DEACTIVATE","STAFF_REACTIVATE","STAFF_RESET_PASSWORD"))
                assertTrue(params.get(2).condition().test(operation),operation);
            assertFalse(params.get(2).condition().test("CUSTOM"));
            assertFalse(params.get(2).condition().test("STAFF_INITIAL_ADMIN"));
            assertFalse(auth.get(2).condition().test("STAFF_CREATE"));
            assertFalse(management.get(2).condition().test("LOGIN"));
            assertTrue(params.get(0).condition().test(0L)); assertFalse(params.get(0).condition().test(-1L));
            assertTrue(params.get(1).condition().test(1L)); assertFalse(params.get(1).condition().test(0L));
            assertTrue(params.get(3).condition().test("42")); assertFalse(params.get(3).condition().test("0042"));
            if(params.size()==5) {
                assertTrue(params.get(4).condition().test("192.0.2.8"));
                assertFalse(params.get(4).condition().test("fake.invalid"));
            }
        }
        assertNotSame(ApprovedJdbcOperations.APPLICATION,StaffManagementSql.combinedCandidateCatalog());
    }
    @Test void exactArityAndLockOrder() {
        StaffManagementSql.templates().forEach((sql,params)->assertEquals(sql.chars().filter(c->c=='?').count(),params.size(),sql));
        assertTrue(StaffManagementSql.LOCK_ALL.endsWith("FORCE INDEX (PRIMARY) ORDER BY id FOR UPDATE"));
        assertEquals(List.of(),StaffManagementSql.templates().get(StaffManagementSql.LOCK_ALL));
    }
    @Test void insertAndVersionContracts() {
        assertTrue(StaffManagementSql.INSERT.contains("1, 1, 0, NULL, 1, 1"));
        assertFalse(StaffManagementSql.RENAME.contains("auth_version = auth_version + 1"));
        for(String sql:List.of(StaffManagementSql.ROLE,StaffManagementSql.DEACTIVATE,StaffManagementSql.REACTIVATE,StaffManagementSql.RESET_PASSWORD)) assertTrue(sql.contains("auth_version = auth_version + 1"));
        assertFalse(StaffManagementSql.RESET_PASSWORD.contains("SET is_active"));
        assertTrue(StaffManagementSql.REACTIVATE.contains("AND is_active = 0"));
    }
    @Test void boundRoleLoginNameAndHashAreRestricted() {
        var params=StaffManagementSql.templates().get(StaffManagementSql.INSERT);
        assertTrue(params.get(0).condition().test("a_1")); assertFalse(params.get(0).condition().test(" A "));
        assertTrue(params.get(1).condition().test("職員")); assertFalse(params.get(1).condition().test(" "));
        assertFalse(params.get(2).condition().test("plaintext")); assertTrue(params.get(3).condition().test("ADMIN")); assertFalse(params.get(3).condition().test("ROOT"));
    }
    @Test void auditOnlyFixedReasonOperationAndNumericTarget() {
        var params=StaffManagementSql.templates().get(StaffManagementSql.FAILURE);
        assertTrue(params.get(2).condition().test("STAFF_RENAME")); assertFalse(params.get(2).condition().test("CUSTOM"));
        assertTrue(params.get(3).condition().test("42")); assertFalse(params.get(3).condition().test("0042"));
        assertTrue(params.get(4).condition().test("CONFLICT")); assertFalse(params.get(4).condition().test("secret"));
        assertThrows(IllegalArgumentException.class,()->StaffManagementSql.withAddress("SELECT 1"));
    }
    @Test void onlyNumericRemoteAddressCanBeRecorded() {
        var p=StaffManagementSql.templates().get(StaffManagementSql.withAddress(StaffManagementSql.SUCCESS)).getLast();
        assertTrue(p.condition().test("192.0.2.8")); assertTrue(p.condition().test("2001:db8::1")); assertFalse(p.condition().test("fake.invalid"));
        assertFalse(p.condition().test("192.0.2.1, 192.0.2.2"));
    }
}
