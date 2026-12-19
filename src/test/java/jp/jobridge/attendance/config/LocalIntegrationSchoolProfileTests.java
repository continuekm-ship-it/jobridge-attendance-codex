package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** QR-IMPL27 DB-free: the school PC profile of the local-integration entry. Only the dedicated schema and application account are allowed on the school server;
 * every other school combination stays refused, the home profile is unchanged, and the gates stay closed. */
class LocalIntegrationSchoolProfileTests {
    private static final String[] SCHOOL = {"--local-integration", "--environment=school", "--target=local_it"};
    private static final Set<String> SQL_MODES = DatabaseSessionValidator.SQL_MODES;

    private static LocalIntegrationEntry.Host scripted(List<String> lines, List<String> secrets) {
        var l = new ArrayDeque<>(lines); var s = new ArrayDeque<>(secrets);
        return new LocalIntegrationEntry.Host() {
            @Override public String line(String p) { return l.poll(); }
            @Override public char[] secret(String p) { String v = s.poll(); return v == null ? null : v.toCharArray(); }
            @Override public void secretOut(String t) { }
        };
    }
    private static List<String> typed(LocalIntegrationTarget.Profile p, String approval) {
        return List.of(p.url(), p.version(), p.dataDirectory(), LocalIntegrationTarget.APP, LocalIntegrationEntry.HOST_PROOF, approval);
    }

    @Test void profileValuesAreTheFixedSchoolServer() {
        var p = LocalIntegrationTarget.SCHOOL_PROFILE;
        assertEquals("jdbc:mariadb://127.0.0.1:3306/jobridge_attendance_local_it", p.url());
        assertEquals("10.4.32-MariaDB", p.version());
        assertEquals("C:\\xampp\\mysql\\data\\", p.dataDirectory());
        assertEquals("APPROVE LOCAL INTEGRATION SCHOOL LOCAL_IT NONADMIN", p.approval());
        assertEquals("APPROVE LOCAL INTEGRATION HOME LOCAL_IT NONADMIN", LocalIntegrationEntry.APPROVAL);
        var e = LocalIntegrationTarget.expected(p);
        assertEquals(DatabaseEnvironment.SCHOOL, e.environment()); assertEquals("jobridge_local_it_app@localhost", e.account()); assertEquals(LocalIntegrationTarget.SCHEMA, e.schema());
        assertTrue(DatabaseEnvironment.SCHOOL.matchesSchoolServer(e.version(), e.dataDirectory()));
        assertEquals(LocalIntegrationTarget.expected(), LocalIntegrationTarget.expected(LocalIntegrationTarget.HOME_PROFILE));
        assertEquals("3307", DatabaseEnvironment.HOME.port()); assertEquals("3306", p.environment().port());
    }

    @Test void validatorAcceptsOnlyTheTwoApprovedSchoolCombinations() {
        var v = new DatabaseSessionValidator();
        var conn = mock(Connection.class);
        // approved school combinations pass the expectation rule (they then fail later on the unprepared mock connection, never with INVALID_EXPECTATION)
        for (var e : List.of(LocalIntegrationTarget.expected(LocalIntegrationTarget.SCHOOL_PROFILE),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, "jobridge_attendance_test", "jobridge_test_app@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL))) {
            var ex = assertThrows(DatabaseSessionValidator.Rejected.class, () -> v.initialize(conn, e));
            assertNotEquals(DatabaseSessionValidator.Reason.INVALID_EXPECTATION, ex.reason(), e.toString());
        }
        // every other school combination stays refused
        for (var e : List.of(
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, LocalIntegrationTarget.SCHEMA, "jobridge_test_app@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, "jobridge_attendance_test", "jobridge_local_it_app@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, LocalIntegrationTarget.SCHEMA, "jobridge_local_it_admin@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, LocalIntegrationTarget.SCHEMA, "root@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, "jobridge_attendance_dev", "jobridge_local_it_app@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected("10.11.20-MariaDB", LocalIntegrationTarget.SCHEMA, "jobridge_local_it_app@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, LocalIntegrationTarget.SCHEMA, "jobridge_local_it_app@localhost", "C:\\other\\data", SQL_MODES, DatabaseEnvironment.SCHOOL))) {
            var ex = assertThrows(DatabaseSessionValidator.Rejected.class, () -> v.initialize(conn, e));
            assertEquals(DatabaseSessionValidator.Reason.INVALID_EXPECTATION, ex.reason(), e.toString());
        }
    }

    @Test void schoolEntryIsStillClosedAndChecksEveryTypedValue() {
        var launches = new AtomicInteger(); var drivers = new AtomicInteger();
        var p = LocalIntegrationTarget.SCHOOL_PROFILE;
        assertEquals(LocalIntegrationEntry.Result.GATE_CLOSED, LocalIntegrationEntry.run(SCHOOL, scripted(typed(p, p.approval()), List.of("x")), () -> { drivers.incrementAndGet(); return null; },
                s -> { }, (src, facts) -> { launches.incrementAndGet(); return () -> { }; }));
        assertEquals(0, launches.get()); assertEquals(0, drivers.get());
        for (int i = 0; i < 4; i++) {                       // the home values are refused on the school profile and vice versa
            var lines = new ArrayList<>(typed(p, p.approval())); lines.set(i, i == 0 ? LocalIntegrationTarget.URL : i == 1 ? LocalIntegrationTarget.VERSION : i == 2 ? LocalIntegrationTarget.DATA_DIRECTORY : "jobridge_test_app");
            var pool = new AtomicInteger();
            assertEquals(LocalIntegrationEntry.Result.TARGET, LocalIntegrationEntry.runApproved(scripted(lines, List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC(), p));
            assertEquals(0, pool.get());
        }
        var pool = new AtomicInteger();
        assertEquals(LocalIntegrationEntry.Result.APPROVAL_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(p, LocalIntegrationEntry.APPROVAL), List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC(), p));
        assertEquals(0, pool.get());
        assertEquals(LocalIntegrationEntry.Result.APPROVAL_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(LocalIntegrationTarget.HOME_PROFILE, p.approval()), List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
    }

    @Test void provisionRunnerKnowsTheSchoolUrlOnlyWithTheSchoolFlag() {
        var t = new LocalItProvisionRunner.Terminal() { public String line(String p) { return null; } public char[] password(String p) { throw new AssertionError("no prompt"); } };
        assertEquals(LocalItProvisionRunner.Result.TARGET, LocalItProvisionRunner.run(new String[] {"--local-it-provision"}, t, LocalItProvisionRunner.SCHOOL_URL, true, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.TARGET, LocalItProvisionRunner.run(new String[] {"--local-it-provision", "--environment=school"}, t, LocalItProvisionRunner.URL, true, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.ARGUMENTS, LocalItProvisionRunner.run(new String[] {"--local-it-provision", "--environment=home"}, t, LocalItProvisionRunner.URL, true, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.GATE_CLOSED, LocalItProvisionRunner.run(new String[] {"--local-it-seed", "--environment=school"}, t, LocalItProvisionRunner.SCHOOL_URL, false, s -> { }));
    }
}
