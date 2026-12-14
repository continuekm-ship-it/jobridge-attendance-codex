package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLFeatureNotSupportedException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** DB-free tests. No real driver, pool, data source, URL or credentials. */
class StaffJdbcSqlTests {
    @Test void catalogIsSeparateFromTheApplication() throws Exception {
        var connection = mock(Connection.class);
        var loan = mock(ValidatingDataSource.Loan.class);
        assertThrows(SQLFeatureNotSupportedException.class,
                () -> ApprovedJdbcOperations.APPLICATION.prepare(connection, StaffJdbcSql.BY_ID, loan));
        verifyNoInteractions(connection, loan);
        assertEquals(18, StaffJdbcSql.templates().size());
        assertNotSame(ApprovedJdbcOperations.APPLICATION, StaffJdbcSql.catalog());
    }

    @Test void rejectsNonExactSqlAndWrongSetterOrMissingBinding() throws Exception {
        var connection = mock(Connection.class);
        var loan = mock(ValidatingDataSource.Loan.class);
        var physical = mock(PreparedStatement.class);
        var catalog = StaffJdbcSql.catalog();
        when(connection.prepareStatement(StaffJdbcSql.BY_ID)).thenReturn(physical);
        assertThrows(SQLFeatureNotSupportedException.class,
                () -> catalog.prepare(connection, StaffJdbcSql.BY_ID + " ", loan));
        try (var ps = catalog.prepare(connection, StaffJdbcSql.BY_ID, loan)) {
            assertThrows(SQLFeatureNotSupportedException.class, ps::executeQuery);
            assertThrows(SQLFeatureNotSupportedException.class, () -> ps.setInt(1, 1));
            assertThrows(SQLFeatureNotSupportedException.class, () -> ps.setLong(1, 0));
            assertThrows(SQLFeatureNotSupportedException.class, () -> ps.setLong(2, 1));
            ps.setLong(1, 7);
            verify(physical).setLong(1, 7);
            ps.clearParameters();
            assertThrows(SQLFeatureNotSupportedException.class, ps::executeQuery);
        }
        verify(physical, never()).executeQuery();
        verify(connection, never()).prepareStatement(StaffJdbcSql.BY_ID + " ");
    }

    @Test void exactSqlWithValidBindingReachesOnlyTheAllowedDelegate() throws Exception {
        var connection = mock(Connection.class);
        var loan = mock(ValidatingDataSource.Loan.class);
        var permit = mock(ValidatingDataSource.Stop.Permit.class);
        var physical = mock(PreparedStatement.class);
        var rows = mock(ResultSet.class);
        when(connection.prepareStatement(StaffJdbcSql.BY_ID)).thenReturn(physical);
        when(loan.admit()).thenReturn(permit);
        when(loan.executionTimeout(5)).thenReturn(5);
        when(physical.executeQuery()).thenReturn(rows);
        when(loan.rows(rows)).thenReturn(rows);
        try (var ps = StaffJdbcSql.catalog().prepare(connection, StaffJdbcSql.BY_ID, loan)) {
            ps.setLong(1, 7);
            assertSame(rows, ps.executeQuery());
        }
        verify(physical).setLong(1, 7);
        verify(physical).executeQuery();
        verify(permit).delegate();
        verify(permit).close();
    }

    @Test void allowsOnlyExplicitBoundTypesAndSafeValues() {
        var rules = StaffJdbcSql.templates();
        assertTrue(rules.get(StaffJdbcSql.BY_LOGIN).get(0).condition().test("synthetic_1"));
        assertFalse(rules.get(StaffJdbcSql.BY_LOGIN).get(0).condition().test("Synthetic"));
        assertFalse(rules.get(StaffJdbcSql.BY_LOGIN).get(0).condition().test("synthetic "));
        assertTrue(rules.get(StaffJdbcSql.FAILURE).get(0).condition().test(4));
        assertFalse(rules.get(StaffJdbcSql.FAILURE).get(0).condition().test(5));
        assertFalse(rules.get(StaffJdbcSql.PASSWORD).get(0).condition().test("plaintext"));
        assertTrue(rules.get(StaffJdbcSql.AUDIT_DENIAL).get(3).condition().test("LOCKED"));
        assertFalse(rules.get(StaffJdbcSql.AUDIT_DENIAL).get(3).condition().test("arbitrary"));
        assertFalse(rules.get(StaffJdbcSql.AUDIT_DENIAL).get(2).condition().test("01"));
        assertTrue(rules.get(StaffJdbcSql.AUDIT_DENIAL).get(2).condition().test("1"));
        assertTrue(StaffJdbcSql.CLEAR_FAILURES.contains("locked_until_epoch_ms = NULL"));
        assertTrue(StaffJdbcSql.PASSWORD.contains("locked_until_epoch_ms = NULL"));
        assertFalse(StaffJdbcSql.SUMMARIES.contains("password_hash"));
        assertFalse(StaffJdbcSql.SUMMARIES.contains("auth_version"));
        assertEquals(List.of(), rules.get(StaffJdbcSql.SUMMARIES));
        rules.forEach((sql, parameters) -> assertEquals(sql.chars().filter(c -> c == '?').count(), parameters.size()));
    }
    @Test void auditAddressAndCountAreFixedBoundValues() {
        var rules = StaffJdbcSql.templates();
        var address = rules.get(StaffJdbcSql.withAddress(StaffJdbcSql.AUDIT_UNKNOWN)).get(1);
        assertTrue(address.condition().test("192.0.2.8"));
        assertTrue(address.condition().test("2001:db8::1"));
        assertFalse(address.condition().test("192.0.2.999"));
        assertFalse(address.condition().test("example.invalid"));
        assertFalse(address.condition().test("127.0.0.1, 192.0.2.8"));
        assertFalse(address.condition().test("fe80::1%eth0"));
        assertThrows(IllegalArgumentException.class, () -> StaffJdbcSql.withAddress("SELECT 1"));
        var count = rules.get(StaffJdbcSql.AUDIT_ADMISSION_RATE).get(1);
        assertTrue(count.condition().test("1"));
        assertTrue(count.condition().test(Long.toString(Long.MAX_VALUE)));
        assertFalse(count.condition().test("0"));
        assertFalse(count.condition().test("01"));
        assertFalse(count.condition().test("9223372036854775808"));
        assertFalse(count.condition().test("RATE_LIMIT=1"));
    }
}
