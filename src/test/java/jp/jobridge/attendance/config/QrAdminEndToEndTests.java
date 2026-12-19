package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import jp.jobridge.attendance.dto.QrPunchResult;
import jp.jobridge.attendance.service.QrGuardService;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;
import jp.jobridge.attendance.service.QrTokenGenerator;
import jp.jobridge.attendance.service.TerminalAuthenticationService;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy;
import jp.jobridge.attendance.service.operations.RecoverySafetyPolicy.StartupEvidence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Initial BLOCKED guard row and administrator reconcile, via the existing QrGuardService over the fake SQL layer. Not DB evidence. */
class QrAdminEndToEndTests {
    private static final long START = Instant.parse("2026-12-19T00:00:00Z").toEpochMilli();
    private final AtomicLong now = new AtomicLong(START);
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
    };
    private QrFakeDatabase db;
    private QrGuardService service;
    private QrGuardTrust trust;
    private final String terminalToken = new QrTokenGenerator().generate();
    private final String userQr = new QrTokenGenerator().generate();

    @BeforeEach void setup() throws Exception {
        db = new QrFakeDatabase();
        var s = db.state;
        s.terminal.putAll(Map.of("id", 7L, "terminal_name", "Terminal-7", "token_hash", new TerminalAuthenticationService().hash(terminalToken),
                "is_active", 1L, "issued_at_epoch_ms", START - 1000, "expires_at_epoch_ms", START - 1000 + TerminalAuthenticationService.LIFETIME_MS,
                "registered_by_staff_id", 1L, "version", 1L));
        s.user.putAll(Map.of("id", 5L, "name", "Taro", "enrollment_start_date", "2026-04-01", "status", "ACTIVE", "version", 2L,
                "created_at_epoch_ms", 1L, "updated_at_epoch_ms", 2L));
        s.credential.putAll(Map.of("id", 9L, "user_id", 5L, "token_hash", new QrTokenGenerator().hash(userQr)));
        s.base.putAll(Map.of("id", 3L, "user_id", 5L, "effective_from_date", "2026-04-01", "start_time", "09:00:00", "end_time", "17:00:00",
                "updated_by_staff_id", 1L, "version", 1L, "created_at_epoch_ms", 1L, "updated_at_epoch_ms", 1L));
        s.staff.putAll(Map.of("id", 1L, "role", "ADMIN", "is_active", 1L, "auth_version", 4L));
        // The registration transaction (stage 3 adapter) creates the terminal and then this initial guard row.
        new QrAdminJdbc(db.connection).insertInitialGuard(7, START - 500);
        trust = mock(QrGuardTrust.class);
        when(trust.key()).thenReturn(new KeyMaterial(1, new byte[32], true));
        when(trust.safety()).thenReturn(new StartupEvidence(RecoverySafetyPolicy.State.NORMAL, true, true, true, true, true, true, true, true));
        when(trust.verifiedPostCsrf()).thenReturn(true);
        when(trust.reconcileAdmin()).thenReturn(new QrGuardTrust.AdminEvidence(1, 4, true, "INITIAL_ACTIVATION"));
        service = new QrGuardService(new QrGuardJdbcRepository(db.source, clock, trust));
    }
    private String state() { return (String) db.state.guard.get("guard_state"); }
    private long version() { return (long) db.state.guard.get("version"); }
    private QrGuardService.Display punch() {
        now.addAndGet(100);
        var r = service.reserve(7, terminalToken, userQr);
        if (r == null) return null;
        now.addAndGet(100);
        return service.execute(7, terminalToken, r.requestId(), userQr, r.version());
    }

    @Test void newTerminalStartsBlockedAndDeniesEverythingUntilReconciled() {
        assertEquals("BLOCKED", state());
        assertEquals("INITIAL", db.state.guard.get("stop_reason"));
        assertEquals(1L, version());
        assertEquals(1, db.state.logs.size());
        assertNull(punch());
        assertTrue(db.state.attendance.isEmpty());
    }
    @Test void initialRowCannotBeCreatedTwice() {
        assertThrows(IllegalStateException.class, () -> new QrAdminJdbc(db.connection).insertInitialGuard(7, START));
        assertEquals(1L, version());
    }
    @Test void administratorReconcileActivatesTheTerminalAndItThenPunches() {
        now.addAndGet(1000);
        assertTrue(service.reconcile(7, 1));
        assertEquals("READY", state());
        assertEquals(2L, version());
        var audit = db.state.logs.get(db.state.logs.size() - 1);
        assertEquals("QR_GUARD_ADMIN_RECONCILED", audit.get("op"));
        var in = punch();
        assertEquals(QrPunchResult.Type.CHECK_IN, in.result().type());
    }
    @Test void reconcileNeedsTrustedAdministratorEvidence() {
        when(trust.reconcileAdmin()).thenReturn(null);
        assertFalse(service.reconcile(7, 1));
        assertEquals("BLOCKED", state());
        when(trust.reconcileAdmin()).thenReturn(new QrGuardTrust.AdminEvidence(1, 4, false, "INITIAL_ACTIVATION")); // worker not drained
        assertFalse(service.reconcile(7, 1));
        when(trust.reconcileAdmin()).thenReturn(new QrGuardTrust.AdminEvidence(1, 5, true, "INITIAL_ACTIVATION")); // stale auth version
        assertFalse(service.reconcile(7, 1));
        db.state.staff.put("role", "STAFF");
        when(trust.reconcileAdmin()).thenReturn(new QrGuardTrust.AdminEvidence(1, 4, true, "INITIAL_ACTIVATION"));
        assertFalse(service.reconcile(7, 1));
        db.state.staff.put("role", "ADMIN"); db.state.staff.put("is_active", 0L);
        assertFalse(service.reconcile(7, 1));
        assertEquals("BLOCKED", state());
        assertEquals(1L, version());
    }
    @Test void reasonCodeMustBeAClosedToken() {
        assertThrows(IllegalArgumentException.class, () -> new QrGuardTrust.AdminEvidence(1, 4, true, "free text; DROP"));
        assertThrows(IllegalArgumentException.class, () -> new QrGuardTrust.AdminEvidence(1, 4, true, null));
    }
    @Test void staleExpectedVersionOrReadyGuardIsNotReconciled() {
        assertFalse(service.reconcile(7, 9));
        now.addAndGet(1000);
        assertTrue(service.reconcile(7, 1));
        assertFalse(service.reconcile(7, 2), "READY has nothing to reconcile");
    }
    @Test void failedSaveLeavesProcessingAndAdministratorCanReleaseItWhenNothingWasWritten() {
        now.addAndGet(1000); assertTrue(service.reconcile(7, 1));
        db.failOn = jp.jobridge.attendance.config.QrPunchSql.REQUEST_INSERT_SUCCESS;
        assertNull(punch(userQr));
        db.failOn = null;
        assertEquals("PROCESSING", state());
        assertNull(punch(userQr), "still denied");
        now.addAndGet(1000);
        assertTrue(service.reconcile(7, version()));
        assertEquals("READY", state());
        assertNotNull(punch(userQr));
    }
    private QrGuardService.Display punch(String qr) {
        now.addAndGet(100);
        var r = service.reserve(7, terminalToken, qr);
        if (r == null) return null;
        now.addAndGet(100);
        return service.execute(7, terminalToken, r.requestId(), qr, r.version());
    }
    @Test void reconcileRefusedWhenAWriteLeftATraceWithoutAResultRow() {
        now.addAndGet(1000); assertTrue(service.reconcile(7, 1));
        db.failOn = jp.jobridge.attendance.config.QrPunchSql.REQUEST_INSERT_SUCCESS;
        assertNull(punch(userQr));
        db.failOn = null;
        assertEquals("PROCESSING", state());
        long since = (long) db.state.guard.get("pending_since_epoch_ms");
        var stray = new java.util.LinkedHashMap<String, Object>();
        stray.put("id", 500L); stray.put("user_id", 5L); stray.put("attendance_date", "2026-12-19"); stray.put("terminal_id", 7L);
        stray.put("is_deleted", 0L); stray.put("updated_at_epoch_ms", since + 10); stray.put("version", 1L);
        db.state.attendance.add(stray);
        now.addAndGet(1000);
        assertFalse(service.reconcile(7, version()));
        assertEquals("PROCESSING", state());
    }
    @Test void resultReadyReconcilesOnlyWithAConsistentCommittedResult() {
        now.addAndGet(1000); assertTrue(service.reconcile(7, 1));
        var in = punch();
        assertEquals("RESULT_READY", state());
        now.addAndGet(500);
        assertTrue(service.reconcile(7, version()), "result row, attendance and scan agree");
        assertEquals("READY", state());
    }
    @Test void resultReadyWithMissingResultRowIsNotReconciled() {
        now.addAndGet(1000); assertTrue(service.reconcile(7, 1));
        punch();
        db.state.requests.clear();
        now.addAndGet(500);
        assertFalse(service.reconcile(7, version()));
        assertEquals("RESULT_READY", state());
    }
    @Test void resultReadyWithMismatchedAttendanceIsNotReconciled() {
        now.addAndGet(1000); assertTrue(service.reconcile(7, 1));
        punch();
        db.state.attendance.get(0).put("actual_start_at_epoch_s", 1L);
        now.addAndGet(500);
        assertFalse(service.reconcile(7, version()));
    }
    @Test void missingAuditRowBlocksReconcile() {
        now.addAndGet(1000); assertTrue(service.reconcile(7, 1));
        punch();
        db.state.logs.removeIf(l -> "QR_GUARD_RESULT_READY".equals(l.get("op")));
        now.addAndGet(500);
        assertFalse(service.reconcile(7, version()));
    }
}
