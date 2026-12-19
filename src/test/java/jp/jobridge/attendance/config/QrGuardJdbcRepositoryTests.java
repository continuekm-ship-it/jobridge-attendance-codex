package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.model.QrTerminalGuard.State;
import jp.jobridge.attendance.repository.QrGuardRepository.Audit;
import jp.jobridge.attendance.repository.QrGuardRepository.Stage;
import jp.jobridge.attendance.repository.QrPunchRepository.Outcome;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Guard adapter decisions on mock JDBC. Real MariaDB/Spring TX behavior needs separate evidence (stage 3). */
class QrGuardJdbcRepositoryTests {
    private static final long NOW = Instant.parse("2026-12-19T00:00:00Z").toEpochMilli();
    private static final String H1 = "a".repeat(64), H2 = "b".repeat(64);
    private final ValidatingDataSource source = mock(ValidatingDataSource.class);
    private final Connection connection = mock(Connection.class);
    private final QrGuardTrust trust = mock(QrGuardTrust.class);
    private PreparedStatement update, audit;
    private QrGuardJdbcRepository repository;

    @BeforeEach void setup() throws Exception {
        repository = new QrGuardJdbcRepository(source, Clock.fixed(Instant.ofEpochMilli(NOW + 10), ZoneOffset.UTC), trust);
        when(trust.key()).thenReturn(new KeyMaterial(1, new byte[32], true));
        when(trust.safety()).thenReturn(new StartupEvidence(RecoverySafetyPolicy.State.NORMAL,
                true, true, true, true, true, true, true, true));
        when(trust.verifiedPostCsrf()).thenReturn(true);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any()))
                .thenAnswer(invocation -> {
                    Function<Connection, Object> work = invocation.getArgument(1);
                    try { return work.apply(connection); }
                    catch (RuntimeException failure) {
                        failure.addSuppressed(new ValidatingDataSource.TransactionFailure(
                                ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
                        throw failure;
                    }
                });
    }

    private void terminal(String sql) throws SQLException {
        var ps = mock(PreparedStatement.class); var rs = mock(ResultSet.class);
        when(connection.prepareStatement(sql)).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong("id")).thenReturn(7L);
        when(rs.getString("terminal_name")).thenReturn("Terminal-7");
        when(rs.getString("token_hash")).thenReturn(H2);
        when(rs.getInt("is_active")).thenReturn(1);
        when(rs.getLong("issued_at_epoch_ms")).thenReturn(NOW - 1000);
        when(rs.getLong("expires_at_epoch_ms")).thenReturn(NOW + 1_000_000);
        when(rs.getLong("registered_by_staff_id")).thenReturn(1L);
        when(rs.getLong("version")).thenReturn(1L);
        when(rs.wasNull()).thenReturn(false, true, true, false); // id, revoked_at(null), revoked_by(null), then required columns
        when(rs.getLong("revoked_at_epoch_ms")).thenReturn(0L);
        when(rs.getLong("revoked_by_staff_id")).thenReturn(0L);
    }
    private void guard(String sql, State state, String hash, Long since, String reason, long updated, long version) throws SQLException {
        var ps = mock(PreparedStatement.class); var rs = mock(ResultSet.class);
        when(connection.prepareStatement(sql)).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(true, false);
        when(rs.getLong("terminal_id")).thenReturn(7L);
        when(rs.getString("guard_state")).thenReturn(state.name());
        when(rs.getString("pending_request_hash")).thenReturn(hash);
        when(rs.getString("pending_fingerprint")).thenReturn(hash == null ? null : H2);
        when(rs.getLong("pending_since_epoch_ms")).thenReturn(since == null ? 0L : since);
        when(rs.getString("stop_reason")).thenReturn(reason);
        when(rs.getLong("updated_at_epoch_ms")).thenReturn(updated);
        when(rs.getLong("version")).thenReturn(version);
        when(rs.wasNull()).thenReturn(since == null, false); // pending_since first, then required columns
    }
    private void writers(int updateCount) throws SQLException {
        update = mock(PreparedStatement.class); audit = mock(PreparedStatement.class);
        when(update.executeUpdate()).thenReturn(updateCount);
        when(audit.executeUpdate()).thenReturn(1);
        when(connection.prepareStatement(startsWith("UPDATE qr_terminal_guard"))).thenReturn(update);
        when(connection.prepareStatement(startsWith("INSERT INTO operation_logs"))).thenReturn(audit);
    }
    private static QrTerminalGuard ready() { return new QrTerminalGuard(7, State.READY, null, null, null, null, NOW - 5, 3); }
    private static QrTerminalGuard reserved() { return new QrTerminalGuard(7, State.RESERVED, H1, H2, NOW + 10, null, NOW + 10, 4); }

    @Test void reserveTransitionCommitsGuardAndAuditTogether() throws Exception {
        terminal(QrJdbcSql.TERMINAL_EXCLUSIVE);
        guard(QrJdbcSql.GUARD_EXCLUSIVE, State.READY, null, null, null, NOW - 5, 3);
        writers(1);
        var done = repository.transact(7, Stage.RESERVE, tx -> {
            var ctx = tx.context();
            assertEquals(State.READY, ctx.guard().state());
            assertEquals(NOW + 10, ctx.now());
            tx.transition(ready(), reserved(), Audit.RESERVED);
            return "OK";
        });
        assertEquals(Outcome.COMMITTED, done.outcome());
        var inOrder = inOrder(connection);
        inOrder.verify(connection).prepareStatement(QrJdbcSql.TERMINAL_EXCLUSIVE);
        inOrder.verify(connection).prepareStatement(QrJdbcSql.GUARD_EXCLUSIVE);
        inOrder.verify(connection).prepareStatement(QrJdbcSql.transition(ready(), reserved()));
        inOrder.verify(connection).prepareStatement(QrJdbcSql.audit(Audit.RESERVED));
        verify(update).setString(1, "RESERVED");
        verify(update).setLong(8, 3L);
        verify(audit).setString(3, "7");
    }

    @Test void staleGuardUpdateCountRollsBackWithoutAudit() throws Exception {
        terminal(QrJdbcSql.TERMINAL_EXCLUSIVE);
        guard(QrJdbcSql.GUARD_EXCLUSIVE, State.READY, null, null, null, NOW - 5, 3);
        writers(0);
        var done = repository.transact(7, Stage.RESERVE, tx -> { tx.context(); tx.transition(ready(), reserved(), Audit.RESERVED); return "OK"; });
        assertEquals(Outcome.ROLLED_BACK, done.outcome());
        assertNull(done.value());
        verify(audit, never()).executeUpdate();
    }

    @Test void transitionMustMatchWhatThisTransactionLocked() throws Exception {
        terminal(QrJdbcSql.TERMINAL_EXCLUSIVE);
        guard(QrJdbcSql.GUARD_EXCLUSIVE, State.READY, null, null, null, NOW - 5, 3);
        writers(1);
        var other = new QrTerminalGuard(7, State.READY, null, null, null, null, NOW - 5, 2);
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.RESERVE,
                tx -> { tx.context(); tx.transition(other, reserved(), Audit.RESERVED); return "OK"; }).outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.RESERVE,
                tx -> { tx.transition(ready(), reserved(), Audit.RESERVED); return "OK"; }).outcome());
        verify(update, never()).executeUpdate();
    }

    @Test void auditAndStageMustMatchTheTransition() throws Exception {
        terminal(QrJdbcSql.TERMINAL_EXCLUSIVE);
        guard(QrJdbcSql.GUARD_EXCLUSIVE, State.READY, null, null, null, NOW - 5, 3);
        writers(1);
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.CLAIM,
                tx -> { tx.context(); tx.transition(ready(), reserved(), Audit.RESERVED); return "OK"; }).outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.RESERVE,
                tx -> { tx.context(); tx.transition(ready(), reserved(), Audit.ADMIN_RECONCILED); return "OK"; }).outcome());
        var skip = new QrTerminalGuard(7, State.RESERVED, H1, H2, NOW + 10, null, NOW + 10, 9);
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.RESERVE,
                tx -> { tx.context(); tx.transition(ready(), skip, Audit.RESERVED); return "OK"; }).outcome());
        verify(update, never()).executeUpdate();
    }

    @Test void missingGuardRowDenies() throws Exception {
        terminal(QrJdbcSql.TERMINAL_EXCLUSIVE);
        var ps = mock(PreparedStatement.class); var rs = mock(ResultSet.class);
        when(connection.prepareStatement(QrJdbcSql.GUARD_EXCLUSIVE)).thenReturn(ps);
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenReturn(false);
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.RESERVE, tx -> { tx.context(); return "OK"; }).outcome());
    }

    @Test void nullCallbackResultRollsBack() throws Exception {
        var done = repository.transact(7, Stage.RESERVE, tx -> null);
        assertEquals(Outcome.ROLLED_BACK, done.outcome());
        assertNull(done.value());
    }

    @Test void lookupUsesSharedLocksAndCannotTransition() throws Exception {
        terminal(QrJdbcSql.TERMINAL_SHARED);
        guard(QrJdbcSql.GUARD_SHARED, State.BLOCKED, null, null, "INITIAL", NOW - 5, 1);
        writers(1);
        assertEquals(Outcome.COMMITTED, repository.transact(7, Stage.LOOKUP, tx -> tx.context().guard().state()).outcome());
        verify(connection, never()).prepareStatement(QrJdbcSql.TERMINAL_EXCLUSIVE);
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.LOOKUP,
                tx -> { tx.context(); tx.transition(ready(), reserved(), Audit.RESERVED); return "OK"; }).outcome());
    }

    @Test void clockBehindGuardTimeDenies() throws Exception {
        terminal(QrJdbcSql.TERMINAL_EXCLUSIVE);
        guard(QrJdbcSql.GUARD_EXCLUSIVE, State.READY, null, null, null, NOW + 1_000, 3);
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.RESERVE, tx -> { tx.context(); return "OK"; }).outcome());
    }

    @Test void stageOneRejectsBusinessAndReconcileOperations() throws Exception {
        assertEquals(Outcome.NOT_STARTED, repository.transact(7, Stage.RECONCILE, tx -> "OK").outcome());
        assertEquals(Outcome.NOT_STARTED, repository.transact(0, Stage.RESERVE, tx -> "OK").outcome());
        assertEquals(Outcome.NOT_STARTED, repository.transact(7, null, tx -> "OK").outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.PUNCH, tx -> tx.preparePunch(null, "x")).outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.PUNCH, tx -> { tx.savePunch(null, null, null); return "x"; }).outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.LOOKUP, tx -> tx.findFinal("x")).outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.ACK, tx -> tx.reconciliation()).outcome());
    }

    @Test void classifyNeverClaimsSuccessWithoutProof() {
        assertEquals(Outcome.UNKNOWN, QrGuardJdbcRepository.classify(new IllegalStateException("x")));
        var rolled = new IllegalStateException("x");
        rolled.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
        assertEquals(Outcome.ROLLED_BACK, QrGuardJdbcRepository.classify(rolled));
        var committed = new IllegalStateException("x");
        committed.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.COMMITTED, Set.of()));
        assertEquals(Outcome.UNKNOWN, QrGuardJdbcRepository.classify(committed));
        var unknown = new IllegalStateException("x");
        unknown.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.UNKNOWN, Set.of()));
        assertEquals(Outcome.UNKNOWN, QrGuardJdbcRepository.classify(unknown));
    }
}
