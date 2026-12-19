package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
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

/** QrGuardService (existing, unchanged) driven against QrGuardJdbcRepository over the stateful fake SQL layer.
 * Checks the reserve -> execute -> lookup -> acknowledge protocol and fail-closed behaviour. Not DB evidence. */
class QrPunchEndToEndTests {
    private static final long START = Instant.parse("2026-12-19T00:00:00Z").toEpochMilli(); // 09:00 JST
    private final AtomicLong now = new AtomicLong(START);
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
    };
    private QrFakeDatabase db;
    private QrGuardService service;
    private final String terminalToken = new QrTokenGenerator().generate();
    private final String userQr = new QrTokenGenerator().generate();

    @BeforeEach void setup() throws Exception {
        db = new QrFakeDatabase();
        var s = db.state;
        s.terminal.putAll(java.util.Map.of("id", 7L, "terminal_name", "Terminal-7", "token_hash", new TerminalAuthenticationService().hash(terminalToken),
                "is_active", 1L, "issued_at_epoch_ms", START - 1000, "expires_at_epoch_ms", START - 1000 + TerminalAuthenticationService.LIFETIME_MS,
                "registered_by_staff_id", 1L, "version", 1L));
        s.guard.putAll(java.util.Map.of("terminal_id", 7L, "guard_state", "READY", "updated_at_epoch_ms", START - 500, "version", 3L));
        s.user.putAll(java.util.Map.of("id", 5L, "name", "Taro", "enrollment_start_date", "2026-04-01", "status", "ACTIVE", "version", 2L,
                "created_at_epoch_ms", 1L, "updated_at_epoch_ms", 2L));
        s.credential.putAll(java.util.Map.of("id", 9L, "user_id", 5L, "token_hash", new QrTokenGenerator().hash(userQr)));
        s.base.putAll(java.util.Map.of("id", 3L, "user_id", 5L, "effective_from_date", "2026-04-01", "start_time", "09:00:00", "end_time", "17:00:00",
                "updated_by_staff_id", 1L, "version", 1L, "created_at_epoch_ms", 1L, "updated_at_epoch_ms", 1L));
        var trust = mock(QrGuardTrust.class);
        when(trust.key()).thenReturn(new KeyMaterial(1, new byte[32], true));
        when(trust.safety()).thenReturn(new StartupEvidence(RecoverySafetyPolicy.State.NORMAL, true, true, true, true, true, true, true, true));
        when(trust.verifiedPostCsrf()).thenReturn(true);
        service = new QrGuardService(new QrGuardJdbcRepository(db.source, clock, trust));
    }

    private QrGuardService.Display punch(String qr) {
        now.addAndGet(100);
        var reservation = service.reserve(7, terminalToken, qr);
        if (reservation == null) return null;
        now.addAndGet(100);
        return service.execute(7, terminalToken, reservation.requestId(), qr, reservation.version());
    }
    private String guardState() { return (String) db.state.guard.get("guard_state"); }

    @Test void checkInThenAcknowledgeThenCooldownThenCheckOut() {
        var in = punch(userQr);
        assertNotNull(in);
        assertEquals(QrPunchResult.Type.CHECK_IN, in.result().type());
        assertEquals("Taro", in.result().displayName());
        assertEquals("RESULT_READY", guardState());
        assertEquals(1, db.state.attendance.size());
        assertEquals(START + 200L, db.state.scan);
        assertNull(punch(userQr), "no new punch is accepted until the result is acknowledged");
        now.addAndGet(3_000);
        assertTrue(service.acknowledge(7, terminalToken, in.receipt()));
        assertEquals("READY", guardState());

        var cooldown = punch(userQr);
        assertEquals(QrPunchResult.Code.COOLDOWN, cooldown.result().code());
        assertEquals(1, db.state.attendance.size());
        now.addAndGet(3_000);
        assertTrue(service.acknowledge(7, terminalToken, cooldown.receipt()));

        now.addAndGet(61_000);
        var out = punch(userQr);
        assertEquals(QrPunchResult.Type.CHECK_OUT, out.result().type());
        assertEquals(1, db.state.attendance.size());
        assertNotNull(db.state.attendance.get(0).get("actual_end_at_epoch_s"));
        assertEquals(2L, db.state.attendance.get(0).get("version"));
    }

    @Test void lookupIsReadOnlyAndRepeatable() {
        var in = punch(userQr);
        var requestId = db.state.requests.get(0).get("request_id").toString();
        int logs = db.state.logs.size();
        long version = (long) db.state.guard.get("version");
        now.addAndGet(500);
        var again = service.lookup(7, terminalToken, requestId, userQr);
        assertEquals(in.result(), again.result());
        assertEquals(logs, db.state.logs.size());
        assertEquals(version, (long) db.state.guard.get("version"));
        assertNull(service.lookup(7, terminalToken, requestId, new QrTokenGenerator().generate()), "different QR does not match the fingerprint");
    }

    @Test void replayOfTheSameRequestNeverWritesAgain() {
        punch(userQr);
        var requestId = db.state.requests.get(0).get("request_id").toString();
        now.addAndGet(100);
        assertNull(service.execute(7, terminalToken, requestId, userQr, 4));
        assertEquals(1, db.state.attendance.size());
        assertEquals(1, db.state.requests.size());
    }

    @Test void failureWhileSavingRollsBackBusinessRowsAndDeniesNewReservations() {
        db.failOn = QrPunchSql.REQUEST_INSERT_SUCCESS;
        assertNull(punch(userQr));
        assertTrue(db.state.attendance.isEmpty(), "attendance insert is rolled back with the failed TX");
        assertNull(db.state.scan);
        assertTrue(db.state.requests.isEmpty());
        assertEquals("PROCESSING", guardState(), "fail closed: guard stays PROCESSING, no retry");
        assertFalse(service.writeFenced(), "a proven rollback is definite; only UNKNOWN fences the service");
        db.failOn = null;
        assertNull(punch(userQr), "the PROCESSING guard denies every new reservation until an administrator reconciles");
        assertTrue(db.state.attendance.isEmpty());
    }

    @Test void unknownQrIsAStoredRejectionAndTheTerminalReturnsToReady() {
        var d = punch(new QrTokenGenerator().generate());
        assertNotNull(d);
        assertEquals(QrPunchResult.Code.INVALID_QR, d.result().code());
        assertNull(d.result().userId());
        assertTrue(db.state.attendance.isEmpty());
        assertNull(db.state.scan);
        assertEquals(1, db.state.requests.size());
        assertEquals("RESULT_READY", guardState());
        assertNull(punch(userQr), "RESULT_READY denies new reservations until acknowledged");
        now.addAndGet(3_000);
        assertTrue(service.acknowledge(7, terminalToken, d.receipt()));
        assertEquals("READY", guardState());
        assertNull(service.reserve(7, new QrTokenGenerator().generate(), userQr), "wrong terminal token is still refused");
    }

    @Test void revokedCredentialLooksLikeAnUnknownQr() {
        db.state.credential.put("revoked_at_epoch_ms", START - 10);
        var d = punch(userQr);
        assertNotNull(d);
        assertEquals(QrPunchResult.Code.INVALID_QR, d.result().code());
        assertNull(d.result().userId());
        assertTrue(db.state.attendance.isEmpty());
        assertNull(db.state.scan);
        assertEquals("RESULT_READY", guardState());
        now.addAndGet(3_000);
        assertTrue(service.acknowledge(7, terminalToken, d.receipt()));
        assertEquals("READY", guardState());
    }

    @Test void blockedOrMissingGuardDeniesReservation() {
        db.state.guard.put("guard_state", "BLOCKED"); db.state.guard.put("stop_reason", "INITIAL");
        assertNull(service.reserve(7, terminalToken, userQr));
        assertEquals("BLOCKED", guardState());
    }
}
