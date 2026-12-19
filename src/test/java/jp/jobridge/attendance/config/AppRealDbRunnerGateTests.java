package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** DB-free: the combined real-DB runner is closed at source level and rejects any argument but the fixed one. */
class AppRealDbRunnerGateTests {
    @Test void gateIsClosedInThisDelivery() throws Exception {
        var ev = new ArrayList<String>();
        var m = AppRealDbRunner.class.getDeclaredMethod("executionApproved");
        m.setAccessible(true);
        assertFalse((boolean) m.invoke(null));
        assertEquals(AppRealDbRunner.Result.GATE_CLOSED, AppRealDbRunner.run(new String[] {"--app-it"}, null, AppRealDbRunner.URL, false, ev::add));
        assertTrue(ev.isEmpty());
    }
    @Test void onlyTheFixedArgumentAndTargetAreAccepted() {
        var ev = new ArrayList<String>();
        assertEquals(AppRealDbRunner.Result.ARGUMENTS, AppRealDbRunner.run(new String[] {"--app-it", "--x"}, null, AppRealDbRunner.URL, true, ev::add));
        assertEquals(AppRealDbRunner.Result.ARGUMENTS, AppRealDbRunner.run(new String[0], null, AppRealDbRunner.URL, true, ev::add));
        assertEquals(AppRealDbRunner.Result.CONSOLE_REQUIRED, AppRealDbRunner.run(new String[] {"--app-it"}, null, AppRealDbRunner.URL, true, ev::add));
        assertEquals(AppRealDbRunner.Result.TARGET, AppRealDbRunner.run(new String[] {"--app-it"}, new AppRealDbRunner.Terminal() {
            public String line(String p) { return ""; } public char[] password(String p) { return "x".toCharArray(); } },
            "jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_cd_it", true, ev::add));
        assertTrue(AppRealDbRunner.URL.startsWith("jdbc:mariadb://127.0.0.1:3307/") && AppRealDbRunner.URL.endsWith("jobridge_attendance_app_it"));
        assertEquals(java.util.List.of("USERS", "SCHEDULES", "ATTENDANCE", "READMODEL", "OPERATIONS"), new ArrayList<>(groupNames()));
    }
    @SuppressWarnings("unchecked") private static java.util.Set<String> groupNames() {
        try { var f = AppRealDbRunner.class.getDeclaredField("GROUPS"); f.setAccessible(true); return ((java.util.Map<String, ?>) f.get(null)).keySet(); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
}
