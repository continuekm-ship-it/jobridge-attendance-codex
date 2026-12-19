package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** DB-free: the real-DB runner is closed at source level and rejects any argument but the fixed one. */
class QrRealDbRunnerGateTests {
    @Test void gateIsClosedInThisDelivery() throws Exception {
        var ev = new ArrayList<String>();
        var m = QrRealDbRunner.class.getDeclaredMethod("executionApproved");
        m.setAccessible(true);
        assertFalse((boolean) m.invoke(null));
        assertEquals(QrRealDbRunner.Result.GATE_CLOSED, QrRealDbRunner.run(new String[] {"--qr-it"}, null, QrRealDbRunner.URL, false, ev::add));
        assertTrue(ev.isEmpty());
    }
    @Test void onlyTheFixedArgumentAndTargetAreAccepted() {
        var ev = new ArrayList<String>();
        assertEquals(QrRealDbRunner.Result.ARGUMENTS, QrRealDbRunner.run(new String[] {"--qr-it", "--x"}, null, QrRealDbRunner.URL, true, ev::add));
        assertEquals(QrRealDbRunner.Result.ARGUMENTS, QrRealDbRunner.run(new String[0], null, QrRealDbRunner.URL, true, ev::add));
        assertEquals(QrRealDbRunner.Result.CONSOLE_REQUIRED, QrRealDbRunner.run(new String[] {"--qr-it"}, null, QrRealDbRunner.URL, true, ev::add));
        assertTrue(QrRealDbRunner.URL.startsWith("jdbc:mariadb://127.0.0.1:3307/") && QrRealDbRunner.URL.endsWith("jobridge_attendance_qr_it"));
    }
}
