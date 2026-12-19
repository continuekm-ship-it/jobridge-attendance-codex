package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** QR-IMPL22 DB-free: the local-integration entry is closed in the source, refuses wrong arguments and every missing confirmation BEFORE any connection or launch. */
class LocalIntegrationEntryGateTests {
    private static final String[] GOOD = {"--local-integration", "--environment=home", "--target=local_it"};

    private static LocalIntegrationEntry.Host scripted(List<String> lines, List<String> secrets) {
        var l = new ArrayDeque<>(lines); var s = new ArrayDeque<>(secrets);
        return new LocalIntegrationEntry.Host() {
            @Override public String line(String p) { return l.poll(); }
            @Override public char[] secret(String p) { String v = s.poll(); return v == null ? null : v.toCharArray(); }
            @Override public void secretOut(String t) { }
        };
    }
    private static List<String> typed(String approval) {
        return List.of(LocalIntegrationTarget.URL, LocalIntegrationTarget.VERSION, LocalIntegrationTarget.DATA_DIRECTORY, LocalIntegrationTarget.APP, LocalIntegrationEntry.HOST_PROOF, approval);
    }

    @Test void theGateIsClosedInTheSourceAndBlocksEvenCorrectArguments() throws Exception {
        String source = Files.readString(Path.of("src/test/java/jp/jobridge/attendance/config/LocalIntegrationEntry.java"));
        assertTrue(source.contains("private static boolean executionApproved() { return false; }"));
        var launches = new AtomicInteger(); var drivers = new AtomicInteger();
        var result = LocalIntegrationEntry.run(GOOD, scripted(typed(LocalIntegrationEntry.APPROVAL), List.of("x")), () -> { drivers.incrementAndGet(); return null; },
                s -> { }, (src, facts) -> { launches.incrementAndGet(); return () -> { }; });
        assertEquals(LocalIntegrationEntry.Result.GATE_CLOSED, result);
        assertEquals(0, launches.get()); assertEquals(0, drivers.get());
    }
    @Test void wrongOrMissingArgumentsAreRefusedFirst() {
        for (String[] args : new String[][] {{}, {"--local-integration"}, {"--local-integration", "--environment=school"}, {"--local-integration", "--environment=school", "--target=cd_it"}, {"--local-integration", "--environment=SCHOOL", "--target=local_it"},
                {"--local-integration", "--environment=home", "--target=cd_it"}, {"--local-integration", "--environment=home", "--target=local_it", "--extra"}})
            assertEquals(LocalIntegrationEntry.Result.ARGUMENTS, LocalIntegrationEntry.run(args, scripted(List.of(), List.of()), () -> null, s -> { }, (a, b) -> () -> { }));
    }
    @Test void typedTargetValuesMustMatchExactly() {
        for (int i = 0; i < 4; i++) {
            var lines = new ArrayList<>(typed(LocalIntegrationEntry.APPROVAL)); lines.set(i, lines.get(i) + "x");
            var pool = new AtomicInteger();
            assertEquals(LocalIntegrationEntry.Result.TARGET, LocalIntegrationEntry.runApproved(scripted(lines, List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
            assertEquals(0, pool.get());
        }
    }
    @Test void approvalPhraseAndPasswordAreRequiredBeforeAnyPool() {
        var pool = new AtomicInteger();
        assertEquals(LocalIntegrationEntry.Result.APPROVAL_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed("approve"), List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
        assertEquals(LocalIntegrationEntry.Result.PASSWORD_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(LocalIntegrationEntry.APPROVAL), List.of()), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
        assertEquals(LocalIntegrationEntry.Result.PASSWORD_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(LocalIntegrationEntry.APPROVAL), List.of("")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
        assertEquals(0, pool.get());
        assertEquals(LocalIntegrationEntry.Result.CONSOLE_REQUIRED, LocalIntegrationEntry.runApproved(null, () -> null, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
    }
    @Test void failedStartupChecksNeverLaunchTheApplication() {
        var source = mock(ValidatingDataSource.class);           // every check fails: nothing can be read
        var launches = new AtomicInteger(); var out = new ArrayList<String>();
        var result = LocalIntegrationEntry.runApproved(scripted(typed(LocalIntegrationEntry.APPROVAL), List.of("pw")), () -> source, out::add, (s, f) -> { launches.incrementAndGet(); return () -> { }; }, Clock.systemUTC());
        assertEquals(LocalIntegrationEntry.Result.CHECKS_FAILED, result);
        assertEquals(0, launches.get());
        assertTrue(out.stream().anyMatch(l -> l.startsWith("STARTUP ")));
        assertTrue(out.stream().noneMatch(l -> l.contains("pw")));
    }
    @Test void theEntryNeverLogsOrPrintsSecretsAndHasNoForcedStop() throws Exception {
        String source = Files.readString(Path.of("src/test/java/jp/jobridge/attendance/config/LocalIntegrationEntry.java"));
        assertFalse(source.contains("System.exit(0)")); assertFalse(source.contains("halt(")); assertFalse(source.contains("getenv"));
    }
}
