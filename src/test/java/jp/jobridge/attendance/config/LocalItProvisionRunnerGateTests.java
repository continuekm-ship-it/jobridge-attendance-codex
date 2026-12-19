package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** QR-IMPL23 DB-free: the provision runner is closed in the source and refuses before any connection. */
class LocalItProvisionRunnerGateTests {
    private static final LocalItProvisionRunner.Terminal T = new LocalItProvisionRunner.Terminal() {
        public String line(String p) { fail("no prompt before the gate"); return null; }
        public char[] password(String p) { fail("no prompt before the gate"); return null; }
    };
    @Test void gateIsClosedInSourceAndBlocksCorrectArguments() throws Exception {
        assertTrue(Files.readString(Path.of("src/test/java/jp/jobridge/attendance/config/LocalItProvisionRunner.java"))
                .contains("private static boolean executionApproved() { return false; }"));
        for (String mode : List.of("--local-it-provision", "--local-it-seed"))
            assertEquals(LocalItProvisionRunner.Result.GATE_CLOSED, LocalItProvisionRunner.run(new String[] {mode}, T, LocalItProvisionRunner.URL, false, s -> { }));
    }
    @Test void wrongArgumentsAreRefusedFirst() {
        for (String[] a : new String[][] {{}, {"--app-it"}, {"--local-it-provision", "--local-it-seed"}, {"--local-it-drop"}})
            assertEquals(LocalItProvisionRunner.Result.ARGUMENTS, LocalItProvisionRunner.run(a, T, LocalItProvisionRunner.URL, true, s -> { }));
    }
    @Test void onlyTheLoopbackLocalItTargetIsAccepted() {
        var t = new LocalItProvisionRunner.Terminal() { public String line(String p) { return null; } public char[] password(String p) { return null; } };
        for (String url : List.of("jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_app_it", "jdbc:mariadb://10.0.0.1:3307/jobridge_attendance_local_it",
                "jdbc:mariadb://127.0.0.1:3306/jobridge_attendance_local_it"))
            assertEquals(LocalItProvisionRunner.Result.TARGET, LocalItProvisionRunner.run(new String[] {"--local-it-provision"}, new LocalItProvisionRunner.Terminal() {
                public String line(String p) { return null; } public char[] password(String p) { throw new AssertionError("no prompt"); } }, url, true, s -> { }));
    }
}
