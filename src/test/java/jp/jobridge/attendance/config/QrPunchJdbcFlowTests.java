package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.model.QrTerminalGuard;
import jp.jobridge.attendance.model.QrTerminalGuard.State;
import jp.jobridge.attendance.repository.QrGuardRepository.Stage;
import jp.jobridge.attendance.repository.QrPunchRepository.Fence;
import jp.jobridge.attendance.repository.QrPunchRepository.Outcome;
import jp.jobridge.attendance.service.QrGuardPolicy;
import jp.jobridge.attendance.service.QrRequestFingerprint;
import jp.jobridge.attendance.service.QrRequestIdService;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.QrTokenGenerator;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** TX-B decisions on scripted mock JDBC (no DB). Real MariaDB locking/commit behaviour needs stage 3 evidence. */
class QrPunchJdbcFlowTests {
    private static final long NOW = Instant.parse("2026-12-19T00:00:00Z").toEpochMilli(); // 09:00 JST, 2026-12-19
    private static final String H2 = "b".repeat(64);
    private final ValidatingDataSource source = mock(ValidatingDataSource.class);
    private final Connection connection = mock(Connection.class);
    private final QrGuardTrust trust = mock(QrGuardTrust.class);
    private final KeyMaterial key = new KeyMaterial(1, new byte[32], true);
    private final String raw = new QrTokenGenerator().generate();
    private final String tokenHash = new QrTokenGenerator().hash(raw);
    private String requestId;
    private String fingerprint;
    private QrGuardJdbcRepository repository;
    private final List<PreparedStatement> writers = new ArrayList<>();

    /** One scripted call: rows returned for the Nth prepareStatement(sql); the last script repeats. */
    @SafeVarargs private void script(String sql, List<Map<String, Object>>... calls) throws Exception {
        int[] index = {0};
        when(connection.prepareStatement(sql)).thenAnswer(inv -> statement(calls[Math.min(index[0]++, calls.length - 1)], 1));
    }
    private void writer(String sql, int count) throws Exception {
        var ps = mock(PreparedStatement.class);
        when(ps.executeUpdate()).thenReturn(count);
        when(connection.prepareStatement(sql)).thenReturn(ps);
        writers.add(ps);
    }
    private PreparedStatement statement(List<Map<String, Object>> rows, int unused) throws Exception {
        var ps = mock(PreparedStatement.class);
        var rs = mock(ResultSet.class);
        int[] cursor = {-1};
        boolean[] wasNull = {false};
        when(ps.executeQuery()).thenReturn(rs);
        when(rs.next()).thenAnswer(i -> ++cursor[0] < rows.size());
        when(rs.getString(anyString())).thenAnswer(i -> { Object v = rows.get(cursor[0]).get(i.<String>getArgument(0)); wasNull[0] = v == null; return v == null ? null : v.toString(); });
        when(rs.getString(1)).thenAnswer(i -> rows.get(cursor[0]).values().iterator().next().toString());
        when(rs.getLong(anyString())).thenAnswer(i -> { Object v = rows.get(cursor[0]).get(i.<String>getArgument(0)); wasNull[0] = v == null; return v == null ? 0L : ((Number) v).longValue(); });
        when(rs.getInt(anyString())).thenAnswer(i -> { Object v = rows.get(cursor[0]).get(i.<String>getArgument(0)); wasNull[0] = v == null; return v == null ? 0 : ((Number) v).intValue(); });
        when(rs.wasNull()).thenAnswer(i -> wasNull[0]);
        return ps;
    }
    private static Map<String, Object> row(Object... kv) {
        var m = new java.util.LinkedHashMap<String, Object>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
    private static final List<Map<String, Object>> NONE = List.of();

    @BeforeEach void setup() throws Exception {
        requestId = new QrRequestIdService().issue(7, 1, NOW - 1000, key);
        fingerprint = new QrRequestFingerprint().compute(7, requestId, raw);
        repository = new QrGuardJdbcRepository(source, Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC), trust);
        when(trust.key()).thenReturn(key);
        when(trust.safety()).thenReturn(new StartupEvidence(RecoverySafetyPolicy.State.NORMAL, true, true, true, true, true, true, true, true));
        when(trust.verifiedPostCsrf()).thenReturn(true);
        when(source.inTransaction(eq(5), org.mockito.ArgumentMatchers.<Function<Connection, Object>>any())).thenAnswer(inv -> {
            Function<Connection, Object> work = inv.getArgument(1);
            try { return work.apply(connection); }
            catch (RuntimeException failure) {
                failure.addSuppressed(new ValidatingDataSource.TransactionFailure(ValidatingDataSource.Outcome.ROLLED_BACK, Set.of()));
                throw failure;
            }
        });
        script(QrJdbcSql.TERMINAL_EXCLUSIVE, List.of(row("id", 7L, "terminal_name", "Terminal-7", "token_hash", H2, "is_active", 1,
                "issued_at_epoch_ms", NOW - 100_000, "expires_at_epoch_ms", NOW + 1_000_000, "registered_by_staff_id", 1L, "version", 1L)));
        script(QrJdbcSql.GUARD_EXCLUSIVE, List.of(row("terminal_id", 7L, "guard_state", "PROCESSING", "pending_request_hash", QrGuardPolicy.requestHash(requestId),
                "pending_fingerprint", fingerprint, "pending_since_epoch_ms", NOW - 1000, "updated_at_epoch_ms", NOW - 1000, "version", 5L)));
        script(QrPunchSql.REQUEST_LOCK, NONE);
        script(QrPunchSql.CREDENTIAL_BY_HASH, List.of(row("id", 9L, "user_id", 5L)));
        script(QrPunchSql.USER_LOCK, List.of(row("id", 5L, "name", "Taro", "enrollment_start_date", "2026-04-01", "status", "ACTIVE",
                "version", 2L, "created_at_epoch_ms", 1L, "updated_at_epoch_ms", 2L)));
        script(QrPunchSql.CREDENTIAL_LOCK, List.of(row("id", 9L, "user_id", 5L, "token_hash", tokenHash)));
        script(QrPunchSql.BASE_READ, List.of(row("id", 3L, "user_id", 5L, "effective_from_date", "2026-04-01", "start_time", "09:00:00",
                "end_time", "17:00:00", "updated_by_staff_id", 1L, "version", 1L, "created_at_epoch_ms", 1L, "updated_at_epoch_ms", 1L)));
        script(QrPunchSql.DAILY_READ, NONE);
    }

    private static Map<String, Object> attendance(long id, Long end, long version, long updated) {
        return row("id", id, "user_id", 5L, "attendance_date", "2026-12-19", "attendance_type", "ONSITE", "scheduled_start_time", "09:00:00",
                "scheduled_end_time", "17:00:00", "schedule_source", "BASE", "actual_start_at_epoch_s", NOW / 1000 - 3600,
                "actual_end_at_epoch_s", end, "start_method", "QR", "end_method", end == null ? null : "QR", "terminal_id", 7L, "is_deleted", 0,
                "version", version, "created_at_epoch_ms", NOW - 3_600_000, "updated_at_epoch_ms", updated);
    }
    private static Map<String, Object> inserted(long id) {
        return row("id", id, "user_id", 5L, "attendance_date", "2026-12-19", "attendance_type", "ONSITE", "scheduled_start_time", "09:00:00",
                "scheduled_end_time", "17:00:00", "schedule_source", "BASE", "actual_start_at_epoch_s", NOW / 1000, "start_method", "QR",
                "terminal_id", 7L, "is_deleted", 0, "version", 1L, "created_at_epoch_ms", NOW, "updated_at_epoch_ms", NOW);
    }
    private void guardWriters() throws Exception {
        writer("UPDATE qr_terminal_guard SET guard_state = ?, pending_request_hash = ?, pending_fingerprint = ?, pending_since_epoch_ms = ?, "
                + "stop_reason = NULL, updated_at_epoch_ms = ?, version = version + 1 WHERE terminal_id = ? AND guard_state = ? AND version = ? "
                + "AND updated_at_epoch_ms = ? AND pending_request_hash = ? AND pending_fingerprint = ? AND pending_since_epoch_ms = ? "
                + "AND stop_reason IS NULL", 1);
        writer(QrJdbcSql.audit(jp.jobridge.attendance.repository.QrGuardRepository.Audit.RESULT_READY), 1);
    }
    private QrPunchResult run(Stage stage) {
        var done = repository.transact(7, stage, tx -> {
            var c = tx.context();
            var b = tx.preparePunch(new Fence(7, 1, 5, requestId, fingerprint), raw);
            var latest = tx.context();
            tx.savePunch(latest.guard(), QrGuardPolicy.result(latest.guard(), latest.now()), b);
            return b.result();
        });
        lastOutcome = done.outcome();
        return done.value();
    }
    private Outcome lastOutcome;
    private void verifyNever(String sql) throws Exception { verify(connection, never()).prepareStatement(sql); }

    @Test void checkInCommitsAttendanceScanRequestAndGuardTogether() throws Exception {
        script(QrPunchSql.SCAN_LOCK, NONE);
        script(QrPunchSql.ATTENDANCE_LOCK, NONE, List.of(inserted(100)));
        String insert = QrPunchSql.attendanceInsert(true, true);
        writer(insert, 1); writer(QrPunchSql.SCAN_INSERT, 1); writer(QrPunchSql.REQUEST_INSERT_SUCCESS, 1); guardWriters();
        var result = run(Stage.PUNCH);
        assertEquals(Outcome.COMMITTED, lastOutcome);
        assertEquals(QrPunchResult.Code.SUCCESS, result.code());
        assertEquals(QrPunchResult.Type.CHECK_IN, result.type());
        assertEquals(100L, result.attendanceId());
        InOrder order = inOrder(connection);
        for (String sql : List.of(QrJdbcSql.TERMINAL_EXCLUSIVE, QrJdbcSql.GUARD_EXCLUSIVE, QrPunchSql.REQUEST_LOCK, QrPunchSql.USER_LOCK,
                QrPunchSql.CREDENTIAL_LOCK, QrPunchSql.SCAN_LOCK, QrPunchSql.ATTENDANCE_LOCK, insert, QrPunchSql.SCAN_INSERT,
                QrPunchSql.REQUEST_INSERT_SUCCESS)) order.verify(connection).prepareStatement(sql);
        verify(writers.get(0)).setString(2, "2026-12-19");
        verifyNever(QrPunchSql.ATTENDANCE_CHECKOUT);
    }

    @Test void checkOutUpdatesTheExistingRowWithVersionGuard() throws Exception {
        long last = NOW - 3_600_000;
        script(QrPunchSql.SCAN_LOCK, List.of(row("user_id", 5L, "last_success_at_epoch_ms", last)));
        script(QrPunchSql.ATTENDANCE_LOCK, List.of(attendance(100, null, 1, NOW - 3_600_000)), List.of(attendance(100, NOW / 1000, 2, NOW)));
        writer(QrPunchSql.ATTENDANCE_CHECKOUT, 1); writer(QrPunchSql.SCAN_UPDATE, 1); writer(QrPunchSql.REQUEST_INSERT_SUCCESS, 1); guardWriters();
        var result = run(Stage.PUNCH);
        assertEquals(Outcome.COMMITTED, lastOutcome);
        assertEquals(QrPunchResult.Type.CHECK_OUT, result.type());
        verify(writers.get(0)).setLong(4, 100L);
        verify(writers.get(0)).setLong(6, 1L);
        verifyNever(QrPunchSql.attendanceInsert(true, true));
    }

    @Test void cooldownIsStoredAsFinalRejectWithoutAttendanceOrScanWrites() throws Exception {
        script(QrPunchSql.SCAN_LOCK, List.of(row("user_id", 5L, "last_success_at_epoch_ms", NOW - 1000)));
        script(QrPunchSql.ATTENDANCE_LOCK, NONE);
        writer(QrPunchSql.REQUEST_INSERT_REJECT, 1); guardWriters();
        var result = run(Stage.PUNCH);
        assertEquals(Outcome.COMMITTED, lastOutcome);
        assertEquals(QrPunchResult.Code.COOLDOWN, result.code());
        verifyNever(QrPunchSql.attendanceInsert(true, true));
        verifyNever(QrPunchSql.SCAN_INSERT); verifyNever(QrPunchSql.SCAN_UPDATE); verifyNever(QrPunchSql.ATTENDANCE_CHECKOUT);
        verify(writers.get(0)).setString(5, "COOLDOWN");
    }

    @Test void staleCheckOutUpdateCountRollsBackEverything() throws Exception {
        script(QrPunchSql.SCAN_LOCK, List.of(row("user_id", 5L, "last_success_at_epoch_ms", NOW - 3_600_000)));
        script(QrPunchSql.ATTENDANCE_LOCK, List.of(attendance(100, null, 1, NOW - 3_600_000)));
        writer(QrPunchSql.ATTENDANCE_CHECKOUT, 0); writer(QrPunchSql.SCAN_UPDATE, 1); writer(QrPunchSql.REQUEST_INSERT_SUCCESS, 1); guardWriters();
        assertNull(run(Stage.PUNCH));
        assertEquals(Outcome.ROLLED_BACK, lastOutcome);
        verifyNever(QrPunchSql.REQUEST_INSERT_SUCCESS);
    }

    @Test void savedRowMustEqualThePlan() throws Exception {
        script(QrPunchSql.SCAN_LOCK, NONE);
        var tampered = new java.util.LinkedHashMap<>(inserted(100)); tampered.put("scheduled_end_time", "18:00:00");
        script(QrPunchSql.ATTENDANCE_LOCK, NONE, List.of(tampered));
        writer(QrPunchSql.attendanceInsert(true, true), 1); writer(QrPunchSql.REQUEST_INSERT_SUCCESS, 1); guardWriters();
        assertNull(run(Stage.PUNCH));
        assertEquals(Outcome.ROLLED_BACK, lastOutcome);
    }

    @Test void unknownCredentialIsStoredAsInvalidQrWithoutUserOrBusinessWrites() throws Exception {
        script(QrPunchSql.CREDENTIAL_BY_HASH, NONE);
        writer(QrPunchSql.REQUEST_INSERT_INVALID, 1); guardWriters();
        var result = run(Stage.PUNCH);
        assertEquals(Outcome.COMMITTED, lastOutcome);
        assertEquals(QrPunchResult.Code.INVALID_QR, result.code());
        assertNull(result.userId());
        verifyNever(QrPunchSql.USER_LOCK); verifyNever(QrPunchSql.SCAN_LOCK); verifyNever(QrPunchSql.ATTENDANCE_LOCK);
        verifyNever(QrPunchSql.attendanceInsert(true, true)); verifyNever(QrPunchSql.SCAN_INSERT); verifyNever(QrPunchSql.ATTENDANCE_CHECKOUT);
        verifyNever(QrPunchSql.REQUEST_INSERT_SUCCESS); verifyNever(QrPunchSql.REQUEST_INSERT_REJECT);
    }

    @Test void revokedCredentialIsStoredAsTheSameInvalidQrWithoutDisclosingTheUser() throws Exception {
        script(QrPunchSql.CREDENTIAL_BY_HASH, List.of(row("id", 9L, "user_id", 5L)));
        script(QrPunchSql.CREDENTIAL_LOCK, List.of(row("id", 9L, "user_id", 5L, "token_hash", tokenHash, "revoked_at_epoch_ms", NOW - 5)));
        writer(QrPunchSql.REQUEST_INSERT_INVALID, 1); guardWriters();
        var result = run(Stage.PUNCH);
        assertEquals(Outcome.COMMITTED, lastOutcome);
        assertEquals(QrPunchResult.Code.INVALID_QR, result.code());
        assertNull(result.userId());
        verifyNever(QrPunchSql.SCAN_LOCK); verifyNever(QrPunchSql.ATTENDANCE_LOCK);
        verifyNever(QrPunchSql.attendanceInsert(true, true)); verifyNever(QrPunchSql.SCAN_INSERT); verifyNever(QrPunchSql.ATTENDANCE_CHECKOUT);
        verifyNever(QrPunchSql.REQUEST_INSERT_SUCCESS); verifyNever(QrPunchSql.REQUEST_INSERT_REJECT);
    }

    @Test void existingRequestIdStillRollsBackEverything() throws Exception {
        script(QrPunchSql.SCAN_LOCK, NONE); script(QrPunchSql.ATTENDANCE_LOCK, NONE);
        script(QrPunchSql.CREDENTIAL_BY_HASH, List.of(row("id", 9L, "user_id", 5L)));
        script(QrPunchSql.CREDENTIAL_LOCK, List.of(row("id", 9L, "user_id", 5L, "token_hash", tokenHash)));
        script(QrPunchSql.REQUEST_LOCK, List.of(row("request_id", requestId)));
        assertNull(run(Stage.PUNCH)); assertEquals(Outcome.ROLLED_BACK, lastOutcome);
        verifyNever(QrPunchSql.REQUEST_INSERT_SUCCESS); verifyNever(QrPunchSql.REQUEST_INSERT_REJECT); verifyNever(QrPunchSql.REQUEST_INSERT_INVALID);
    }

    @Test void differentQrThanReservedIsRefusedBeforeAnyBusinessRead() throws Exception {
        String other = new QrTokenGenerator().generate();
        var done = repository.transact(7, Stage.PUNCH, tx -> {
            tx.context();
            return tx.preparePunch(new Fence(7, 1, 5, requestId, fingerprint), other);
        });
        assertEquals(Outcome.ROLLED_BACK, done.outcome());
        verifyNever(QrPunchSql.REQUEST_LOCK);
    }

    @Test void preparePunchOnlyInPunchStageAndOnlyOnce() throws Exception {
        script(QrPunchSql.SCAN_LOCK, NONE); script(QrPunchSql.ATTENDANCE_LOCK, NONE);
        var done = repository.transact(7, Stage.CLAIM, tx -> { tx.context(); return tx.preparePunch(new Fence(7, 1, 5, requestId, fingerprint), raw); });
        assertEquals(Outcome.ROLLED_BACK, done.outcome());
        var twice = repository.transact(7, Stage.PUNCH, tx -> {
            tx.context(); var f = new Fence(7, 1, 5, requestId, fingerprint);
            tx.preparePunch(f, raw); return tx.preparePunch(f, raw);
        });
        assertEquals(Outcome.ROLLED_BACK, twice.outcome());
    }

    @Test void findFinalRebuildsTheStoredResultAndRejectsOtherTerminal() throws Exception {
        script(QrJdbcSql.TERMINAL_SHARED, List.of(row("id", 7L, "terminal_name", "Terminal-7", "token_hash", H2, "is_active", 1,
                "issued_at_epoch_ms", NOW - 100_000, "expires_at_epoch_ms", NOW + 1_000_000, "registered_by_staff_id", 1L, "version", 1L)));
        script(QrJdbcSql.GUARD_SHARED, List.of(row("terminal_id", 7L, "guard_state", "BLOCKED", "stop_reason", "INITIAL",
                "updated_at_epoch_ms", NOW - 1000, "version", 1L)));
        script(QrPunchSql.REQUEST_READ, List.of(row("request_id", requestId, "terminal_id", 7L, "request_fingerprint", fingerprint, "user_id", 5L,
                "attendance_id", 100L, "result_code", "SUCCESS", "result_type", "CHECK_IN", "actual_at_epoch_s", NOW / 1000,
                "processed_at_epoch_ms", NOW, "display_name", "Taro")));
        var done = repository.transact(7, Stage.LOOKUP, tx -> { tx.context(); return tx.findFinal(requestId); });
        assertEquals(Outcome.COMMITTED, done.outcome());
        assertEquals(new QrPunchResult(QrPunchResult.Code.SUCCESS, QrPunchResult.Type.CHECK_IN, 5L, 100L, NOW / 1000, "Taro"), done.value().result());
        assertEquals(fingerprint, done.value().fingerprint());
        script(QrPunchSql.REQUEST_READ, List.of(row("request_id", requestId, "terminal_id", 8L, "request_fingerprint", fingerprint, "user_id", 5L,
                "result_code", "COOLDOWN", "processed_at_epoch_ms", NOW)));
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.LOOKUP, tx -> { tx.context(); return tx.findFinal(requestId); }).outcome());
        assertEquals(Outcome.ROLLED_BACK, repository.transact(7, Stage.LOOKUP, tx -> tx.findFinal(requestId)).outcome()); // no context first
    }
}
