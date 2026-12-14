package jp.jobridge.attendance.config;

import java.sql.Connection;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StaffManagementSqlTests {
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
