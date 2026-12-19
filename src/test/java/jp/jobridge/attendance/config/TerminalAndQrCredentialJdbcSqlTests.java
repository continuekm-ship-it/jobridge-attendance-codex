package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.util.Map;
import java.util.List;
import jp.jobridge.attendance.repository.QrCredentialRepository;
import jp.jobridge.attendance.repository.TerminalRepository;
import jp.jobridge.attendance.service.QrCredentialService;
import jp.jobridge.attendance.service.TerminalRegistrationService;
import org.junit.jupiter.api.Test;

/** QR-IMPL20 DB-free: both catalogs are closed and one rule per placeholder; the repositories refuse everything but a READY plan before touching a connection. */
class TerminalAndQrCredentialJdbcSqlTests {
    private static long placeholders(String sql) { return sql.chars().filter(ch -> ch == '?').count(); }
    private static final List<Map<String, List<ApprovedJdbcOperations.Parameter>>> CATALOGS = List.of(TerminalJdbcSql.templates(), QrCredentialJdbcSql.templates());

    @Test void everyTemplateHasExactlyOneRulePerPlaceholder() {
        CATALOGS.forEach(c -> c.forEach((sql, rules) -> assertEquals(placeholders(sql), rules.size(), sql)));
    }
    @Test void closedStatementSetNoDeleteNoSelectStarNoNullBinding() {
        CATALOGS.forEach(c -> c.keySet().forEach(sql -> {
            String s = sql.toUpperCase();
            assertFalse(s.contains("DELETE") || s.startsWith("DROP") || s.startsWith("ALTER") || s.startsWith("TRUNCATE") || s.contains("SELECT *"), sql);
            assertTrue(s.startsWith("SELECT") || s.startsWith("UPDATE ") || s.startsWith("INSERT INTO "), sql);
            if (s.startsWith("UPDATE")) assertTrue(s.contains(" WHERE ID = ?") || s.contains(" WHERE ID = ? AND"), sql);
            assertFalse(s.contains("TOKEN_HASH FROM") && s.contains("OPERATION_LOGS"), sql);
        }));
        assertEquals(7, TerminalJdbcSql.templates().size());
        assertEquals(7, QrCredentialJdbcSql.templates().size());
    }
    @Test void auditsNeverCarryTokensOrHashes() {
        for (var c : CATALOGS) {
            String audit = c.keySet().stream().filter(s -> s.startsWith("INSERT INTO operation_logs")).findFirst().orElseThrow();
            assertTrue(audit.contains("NULL, NULL, NULL)"), audit);        // reason_code, source_address, details stay NULL
            var rules = c.get(audit);
            assertEquals(4, rules.size());
            assertFalse(rules.get(2).condition().test("TERMINAL_TOKEN=abc"));
            assertFalse(rules.get(3).condition().test("abc"));
        }
        assertTrue(TerminalJdbcSql.templates().get(TerminalJdbcSql.AUDIT).get(2).condition().test("TERMINAL_REGISTER"));
        assertFalse(TerminalJdbcSql.templates().get(TerminalJdbcSql.AUDIT).get(2).condition().test("QR_ISSUE"));
        assertTrue(QrCredentialJdbcSql.templates().get(QrCredentialJdbcSql.AUDIT).get(2).condition().test("QR_REVOKE"));
        assertFalse(QrCredentialJdbcSql.templates().get(QrCredentialJdbcSql.AUDIT).get(2).condition().test("TERMINAL_REVOKE"));
    }
    @Test void hashAndNameRulesRejectBadValues() {
        var ins = TerminalJdbcSql.templates().get(TerminalJdbcSql.INSERT);
        assertFalse(ins.get(0).condition().test(" padded ")); assertFalse(ins.get(0).condition().test("")); assertTrue(ins.get(0).condition().test("Front desk"));
        assertFalse(ins.get(1).condition().test("ABC")); assertTrue(ins.get(1).condition().test("a".repeat(64)));
        var qr = QrCredentialJdbcSql.templates().get(QrCredentialJdbcSql.INSERT);
        assertFalse(qr.get(1).condition().test("g".repeat(64))); assertTrue(qr.get(1).condition().test("0".repeat(64)));
        assertFalse(qr.get(0).condition().test(0L));
    }
    @Test void applicationCatalogStaysEmpty() throws Exception {
        var f = ApprovedJdbcOperations.class.getDeclaredField("templates");
        f.setAccessible(true);
        assertTrue(((Map<?, ?>) f.get(ApprovedJdbcOperations.APPLICATION)).isEmpty());
    }
    @Test void onlyReadyPlansReachTheDatabase() {
        var source = mock(ValidatingDataSource.class);
        var terminals = new TerminalJdbcRepository(source, Clock.systemUTC());
        var credentials = new QrCredentialJdbcRepository(source, Clock.systemUTC());
        assertEquals(TerminalRepository.Outcome.NOT_STARTED, terminals.write(null).outcome());
        var denied = new TerminalRegistrationService().plan(null, null, null, 1L, null);
        assertEquals(TerminalRepository.Outcome.NOT_STARTED, terminals.write(denied).outcome());
        assertEquals(QrCredentialRepository.Outcome.NOT_STARTED, credentials.write(null, 1).outcome());
        var rejected = new QrCredentialService().plan(null, null, null, 0, 0, null);
        assertEquals(QrCredentialRepository.Outcome.NOT_STARTED, credentials.write(rejected, 1).outcome());
        verifyNoInteractions(source);
    }
    @Test void failureClassificationNeverClaimsSuccess() {
        assertEquals(TerminalRepository.Outcome.UNKNOWN, TerminalJdbcRepository.classify(new IllegalStateException("x")));
        assertEquals(TerminalRepository.Outcome.NOT_STARTED, TerminalJdbcRepository.classify(new ValidatingDataSource.TransactionNotStarted(false)));
        assertEquals(QrCredentialRepository.Outcome.UNKNOWN, QrCredentialJdbcRepository.classify(new IllegalStateException("x")));
    }
}
