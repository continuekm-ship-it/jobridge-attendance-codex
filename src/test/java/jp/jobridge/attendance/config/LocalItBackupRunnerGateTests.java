package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** QR-IMPL25 DB-free: the backup runner is closed in the source, refuses wrong arguments first, and its crypto round-trips and rejects tampering. */
class LocalItBackupRunnerGateTests {
    private static final LocalItProvisionRunner.Terminal T = new LocalItProvisionRunner.Terminal() {
        public String line(String p) { fail("no prompt before the gate"); return null; }
        public char[] password(String p) { fail("no prompt before the gate"); return null; }
    };
    @Test void gateIsClosedInSourceAndBlocksCorrectArguments() throws Exception {
        assertTrue(Files.readString(Path.of("src/test/java/jp/jobridge/attendance/config/LocalItBackupRunner.java")).contains("private static boolean executionApproved() { return false; }"));
        for (String mode : List.of("--local-it-backup", "--local-it-restore-check"))
            assertEquals(LocalItBackupRunner.Result.GATE_CLOSED, LocalItBackupRunner.run(new String[] {mode}, T, LocalItBackupRunner.HOST, Path.of("x"), false, s -> { }));
    }
    @Test void wrongArgumentsAreRefusedFirst() {
        for (String[] a : new String[][] {{}, {"--local-it-provision"}, {"--local-it-backup", "--local-it-restore-check"}})
            assertEquals(LocalItBackupRunner.Result.ARGUMENTS, LocalItBackupRunner.run(a, T, LocalItBackupRunner.HOST, Path.of("x"), true, s -> { }));
    }
    @Test void onlyTheLoopbackTargetIsAccepted() {
        assertEquals(LocalItBackupRunner.Result.TARGET, LocalItBackupRunner.run(new String[] {"--local-it-backup"}, T, "jdbc:mariadb://10.0.0.1:3307/", Path.of("x"), true, s -> { }));
        assertEquals(LocalItBackupRunner.Result.TARGET, LocalItBackupRunner.run(new String[] {"--local-it-backup"}, T, "jdbc:mariadb://127.0.0.1:3306/", Path.of("x"), true, s -> { }));
    }
    @Test void cryptoRoundTripsAndRejectsWrongPassphraseAndTampering() throws Exception {
        byte[] plain = "INSERT INTO t VALUES (1)\n日本語".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] enc = LocalItBackupRunner.encrypt(plain, "correct-pass-123".toCharArray());
        assertFalse(new String(enc, java.nio.charset.StandardCharsets.ISO_8859_1).contains("INSERT"));
        assertArrayEquals(plain, LocalItBackupRunner.decrypt(enc, "correct-pass-123".toCharArray()));
        assertThrows(Exception.class, () -> LocalItBackupRunner.decrypt(enc, "wrong-pass-123456".toCharArray()));
        byte[] t = enc.clone(); t[t.length - 3] ^= 1;
        assertThrows(Exception.class, () -> LocalItBackupRunner.decrypt(t, "correct-pass-123".toCharArray()));
        assertNotEquals(LocalItBackupRunner.sha256(enc), LocalItBackupRunner.sha256(t));
    }
}
