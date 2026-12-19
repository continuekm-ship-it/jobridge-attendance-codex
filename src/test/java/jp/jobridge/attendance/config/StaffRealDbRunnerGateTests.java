package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** DB-free: the real-DB runner is closed at source level and rejects any argument but the fixed one. */
class StaffRealDbRunnerGateTests {
    @Test void gateIsClosedInThisDelivery() throws Exception {
        var ev = new ArrayList<String>();
        var m = StaffRealDbRunner.class.getDeclaredMethod("executionApproved");
        m.setAccessible(true);
        assertFalse((boolean) m.invoke(null));
        assertEquals(StaffRealDbRunner.Result.GATE_CLOSED, StaffRealDbRunner.run(new String[] {"--staff-it"}, null, StaffRealDbRunner.URL, false, ev::add));
        assertTrue(ev.isEmpty());
    }
    @Test void onlyTheFixedArgumentAndTargetAreAccepted() {
        var ev = new ArrayList<String>();
        assertEquals(StaffRealDbRunner.Result.ARGUMENTS, StaffRealDbRunner.run(new String[] {"--staff-it", "--x"}, null, StaffRealDbRunner.URL, true, ev::add));
        assertEquals(StaffRealDbRunner.Result.ARGUMENTS, StaffRealDbRunner.run(new String[0], null, StaffRealDbRunner.URL, true, ev::add));
        assertEquals(StaffRealDbRunner.Result.CONSOLE_REQUIRED, StaffRealDbRunner.run(new String[] {"--staff-it"}, null, StaffRealDbRunner.URL, true, ev::add));
        assertTrue(StaffRealDbRunner.URL.startsWith("jdbc:mariadb://127.0.0.1:3307/") && StaffRealDbRunner.URL.endsWith("jobridge_attendance_staff_it"));
    }
}
