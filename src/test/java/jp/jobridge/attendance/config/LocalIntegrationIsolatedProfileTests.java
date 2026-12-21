package jp.jobridge.attendance.config;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.sql.Connection;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** QR-IMPL30 DB-free: the dedicated MariaDB 10.4.32 instance on the school PC (127.0.0.1:3307, its own data directory). The shared school server profile,
 * the home profile and every gate stay as they were; the new profile cannot be mixed up with either. */
class LocalIntegrationIsolatedProfileTests {
    private static final String[] ISOLATED = {"--local-integration", "--environment=school-isolated", "--target=local_it"};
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

    @Test void profileValuesAreTheFixedDedicatedInstance() {
        var p = LocalIntegrationTarget.SCHOOL_ISOLATED_PROFILE;
        assertEquals("jdbc:mariadb://127.0.0.1:3307/jobridge_attendance_local_it", p.url());
        assertEquals("10.4.32-MariaDB", p.version());
        assertEquals("C:\\dev\\codex\\mariadb-school\\data\\", p.dataDirectory());
        assertEquals("APPROVE LOCAL INTEGRATION SCHOOL ISOLATED LOCAL_IT NONADMIN", p.approval());
        var e = LocalIntegrationTarget.expected(p);
        assertEquals(DatabaseEnvironment.HOME, e.environment());
        assertEquals("3307", e.environment().port());
        assertEquals("jobridge_local_it_app@localhost", e.account());
        assertEquals(LocalIntegrationTarget.SCHEMA, e.schema());
        assertEquals("10.4.32-MariaDB", e.version());
        assertEquals("C:\\dev\\codex\\mariadb-school\\data\\", e.dataDirectory());
        assertNotEquals(LocalIntegrationTarget.HOME_PROFILE, p);
        assertNotEquals(LocalIntegrationTarget.SCHOOL_PROFILE, p);
        // the other two profiles are unchanged
        assertEquals("10.11.20-MariaDB", LocalIntegrationTarget.HOME_PROFILE.version());
        assertEquals("C:\\xampp\\mysql\\data\\", LocalIntegrationTarget.SCHOOL_PROFILE.dataDirectory());
        assertEquals(LocalIntegrationTarget.expected(), LocalIntegrationTarget.expected(LocalIntegrationTarget.HOME_PROFILE));
    }

    @Test void validatorStillRefusesEveryOtherSchoolServerCombination() {
        var v = new DatabaseSessionValidator();
        var conn = mock(Connection.class);
        // the dedicated instance expectation passes the expectation rule (it then fails later on the unprepared mock connection, never with INVALID_EXPECTATION)
        var ok = assertThrows(DatabaseSessionValidator.Rejected.class, () -> v.initialize(conn, LocalIntegrationTarget.expected(LocalIntegrationTarget.SCHOOL_ISOLATED_PROFILE)));
        assertNotEquals(DatabaseSessionValidator.Reason.INVALID_EXPECTATION, ok.reason());
        // the shared school server (port 3306) is still limited to the two approved combinations
        for (var e : List.of(
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, LocalIntegrationTarget.SCHEMA, "jobridge_local_it_admin@localhost", DatabaseEnvironment.SCHOOL_DATADIR, SQL_MODES, DatabaseEnvironment.SCHOOL),
                new DatabaseSessionValidator.Expected(DatabaseEnvironment.SCHOOL_VERSION, LocalIntegrationTarget.SCHEMA, "jobridge_local_it_app@localhost", LocalIntegrationTarget.SCHOOL_ISOLATED_DATA_DIRECTORY, SQL_MODES, DatabaseEnvironment.SCHOOL))) {
            var ex = assertThrows(DatabaseSessionValidator.Rejected.class, () -> v.initialize(conn, e));
            assertEquals(DatabaseSessionValidator.Reason.INVALID_EXPECTATION, ex.reason(), e.toString());
        }
    }

    @Test void entryIsStillClosedAndChecksEveryTypedValue() {
        var launches = new AtomicInteger(); var drivers = new AtomicInteger();
        var p = LocalIntegrationTarget.SCHOOL_ISOLATED_PROFILE;
        assertEquals(LocalIntegrationEntry.Result.GATE_CLOSED, LocalIntegrationEntry.run(ISOLATED, scripted(typed(p, p.approval()), List.of("x")), () -> { drivers.incrementAndGet(); return null; },
                s -> { }, (src, facts) -> { launches.incrementAndGet(); return () -> { }; }));
        assertEquals(0, launches.get()); assertEquals(0, drivers.get());
        assertEquals(LocalIntegrationEntry.Result.ARGUMENTS, LocalIntegrationEntry.run(new String[] {"--local-integration", "--environment=isolated", "--target=local_it"}, scripted(List.of(), List.of()), () -> null, s -> { }, (a, b) -> () -> { }));
        for (int i = 0; i < 4; i++) {                       // the home and shared-school values are refused on the dedicated-instance profile
            for (var other : List.of(LocalIntegrationTarget.HOME_PROFILE, LocalIntegrationTarget.SCHOOL_PROFILE)) {
                var lines = new ArrayList<>(typed(p, p.approval()));
                String v = switch (i) { case 0 -> other.url(); case 1 -> other.version(); case 2 -> other.dataDirectory(); default -> "jobridge_test_app"; };
                if (v.equals(lines.get(i))) continue;       // identical value (the port 3307 URL is shared with the home profile): the version/data directory differ
                lines.set(i, v);
                var pool = new AtomicInteger();
                assertEquals(LocalIntegrationEntry.Result.TARGET, LocalIntegrationEntry.runApproved(scripted(lines, List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC(), p));
                assertEquals(0, pool.get());
            }
        }
        // the approval phrase of another profile is refused, and the new phrase is refused on the other profiles
        var pool = new AtomicInteger();
        for (var phrase : List.of(LocalIntegrationEntry.APPROVAL, LocalIntegrationTarget.SCHOOL_PROFILE.approval())) {
            assertEquals(LocalIntegrationEntry.Result.APPROVAL_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(p, phrase), List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC(), p));
        }
        assertEquals(LocalIntegrationEntry.Result.APPROVAL_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(LocalIntegrationTarget.HOME_PROFILE, p.approval()), List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC()));
        assertEquals(LocalIntegrationEntry.Result.APPROVAL_REQUIRED, LocalIntegrationEntry.runApproved(scripted(typed(LocalIntegrationTarget.SCHOOL_PROFILE, p.approval()), List.of("pw")), () -> { pool.incrementAndGet(); return null; }, s -> { }, (a, b) -> () -> { }, Clock.systemUTC(), LocalIntegrationTarget.SCHOOL_PROFILE));
        assertEquals(0, pool.get());
    }

    @Test void provisionRunnerAcceptsTheNewFlagOnlyWithTheHomePortUrlAndStaysClosed() {
        var t = new LocalItProvisionRunner.Terminal() { public String line(String p) { return null; } public char[] password(String p) { throw new AssertionError("no prompt"); } };
        assertEquals("--environment=school-isolated", LocalItProvisionRunner.ISOLATED_FLAG);
        assertEquals(LocalItProvisionRunner.Result.GATE_CLOSED, LocalItProvisionRunner.run(new String[] {"--local-it-provision", "--environment=school-isolated"}, t, LocalItProvisionRunner.URL, false, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.TARGET, LocalItProvisionRunner.run(new String[] {"--local-it-provision", "--environment=school-isolated"}, t, LocalItProvisionRunner.SCHOOL_URL, true, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.ARGUMENTS, LocalItProvisionRunner.run(new String[] {"--local-it-provision", "--environment=isolated"}, t, LocalItProvisionRunner.URL, true, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.ARGUMENTS, LocalItProvisionRunner.run(new String[] {"--local-it-seed", "--environment=home"}, t, LocalItProvisionRunner.URL, true, s -> { }));
        assertEquals(LocalItProvisionRunner.Result.GATE_CLOSED, LocalItProvisionRunner.run(new String[] {"--local-it-seed", "--environment=school"}, t, LocalItProvisionRunner.SCHOOL_URL, false, s -> { }));
    }
}
