package jp.jobridge.attendance.config;

import java.sql.Driver;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.function.Consumer;
import jp.jobridge.attendance.dto.AuthenticationResult;
import jp.jobridge.attendance.dto.SessionStatus;
import jp.jobridge.attendance.dto.StaffManagementResult;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.repository.AuthenticationStateRepository;
import jp.jobridge.attendance.security.AuthenticationAdmissionControl;
import jp.jobridge.attendance.security.LoginAttemptPolicy;
import jp.jobridge.attendance.security.PasswordHashService;
import jp.jobridge.attendance.security.StaffPrincipal;
import jp.jobridge.attendance.security.UnknownLoginAttemptTracker;
import jp.jobridge.attendance.service.AuthenticationService;
import jp.jobridge.attendance.service.PasswordChangeService;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.StaffManagementService;
import static jp.jobridge.attendance.dto.StaffManagementResult.Status.*;
import static jp.jobridge.attendance.config.Imp02CdDatabaseCases.Subject.*;
import static jp.jobridge.attendance.config.Imp02CdDatabaseVerification.require;

/** Test-classpath business fixture. The manual connection check never constructs it. */
final class Imp02CdDatabaseCases implements AutoCloseable {
    enum Subject { ADMIN, PEER, WORKER, CREATED }

    // A per-scenario fixture maps approved synthetic logins to the IDs allocated by the fixture owner.
    static final class Fixture {
        private static final Pattern RUN_LABEL = Pattern.compile("[a-z0-9]{1,24}");
        private final String label;
        private final Map<Subject, Long> ids;
        private final Map<Subject, String> loginOverrides = new EnumMap<>(Subject.class);

        Fixture(String label, Map<Subject, Long> ids) {
            if (label == null || !RUN_LABEL.matcher(label).matches()) throw new IllegalArgumentException("FIXTURE_RUN");
            var copy = new EnumMap<Subject, Long>(Subject.class);
            copy.putAll(ids);
            if (copy.values().stream().anyMatch(id -> id == null || id <= 0)
                    || new HashSet<>(copy.values()).size() != copy.size()) throw new IllegalArgumentException("FIXTURE_IDS");
            this.label = label;
            this.ids = copy;
        }

        synchronized String login(Subject subject) { return loginOverrides.getOrDefault(subject,
                "cd-" + label + "-" + subject.name().toLowerCase(java.util.Locale.ROOT)); }

        synchronized String bootstrapAlternateLogin() { return "cd-" + label + "-initial-alt"; }

        synchronized void adoptAdministrator(String login) {
            if (login == null || !(login.equals(login(ADMIN)) || login.equals(bootstrapAlternateLogin())))
                throw new IllegalStateException("BOOTSTRAP_WINNER_NOT_APPROVED");
            loginOverrides.put(ADMIN, login);
        }

        synchronized long id(Subject subject) {
            Long id = ids.get(subject);
            if (id == null) throw new IllegalArgumentException("FIXTURE_TARGET_NOT_APPROVED");
            return id;
        }

        synchronized void register(Subject subject, Imp02CdDatabaseVerification.Staff row) {
            if (row.id() <= 0 || !login(subject).equals(row.login()) || ids.containsKey(subject)
                    || ids.containsValue(row.id())) throw new IllegalStateException("FIXTURE_REGISTRATION_MISMATCH");
            ids.put(subject, row.id());
        }

        void require(Subject subject, StaffAccount account) {
            if (account == null || account.id() != id(subject) || !login(subject).equals(account.loginId())) {
                throw new IllegalStateException("FIXTURE_ACCOUNT_MISMATCH");
            }
        }
    }

    static final class ScenarioClock extends Clock {
        private final AtomicReference<Instant> time;

        ScenarioClock(Instant start) { time = new AtomicReference<>(start); }

        void advanceTo(Instant next) {
            time.updateAndGet(current -> {
                if (next.isBefore(current)) throw new IllegalArgumentException("SCENARIO_TIME_REVERSAL");
                return next;
            });
        }

        @Override public Instant instant() { return time.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) {
            return ZoneOffset.UTC.equals(zone) ? this : ((InstantSource) this::instant).withZone(zone);
        }
    }

    private final Fixture fixture;
    private final Imp02CdDatabaseVerification verification;
    private final DatabaseConnectionFactory.Imp02CdBusiness business;
    private final AuthenticationService authentication;
    private final PasswordChangeService passwords;
    private final StaffManagementService management;
    private final SessionService sessions;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final Set<StaffPrincipal> issued = Collections.synchronizedSet(
            Collections.newSetFromMap(new IdentityHashMap<>()));

    Imp02CdDatabaseCases(Driver driver, String password, Fixture fixture, ScenarioClock clock, PasswordHashService hashes) {
        this(driver, password, fixture, clock, hashes, null);
    }

    Imp02CdDatabaseCases(Driver driver, String password, Fixture fixture, ScenarioClock clock, PasswordHashService hashes,
            Imp02CdDatabaseVerification verification) {
        this.fixture = fixture;
        this.verification = verification;
        business = DatabaseConnectionFactory.prepareImp02CdBusiness(password, driver, clock);
        var admission = new AuthenticationAdmissionControl(clock, event -> stopped.set(true));
        authentication = new AuthenticationService(business.staff(), business.authentication(), hashes, admission,
                new UnknownLoginAttemptTracker(), clock);
        passwords = new PasswordChangeService(business.staff(), business.authentication(), hashes, admission, clock);
        management = new StaffManagementService(business.management(), hashes, admission, clock);
        sessions = new SessionService(business.staff(), clock);
    }

    StaffPrincipal login(Subject subject, String password, AuthenticationResult.Status expected) {
        requireRunning();
        var before = verified(subject);
        var result = authentication.authenticate(fixture.login(subject), password);
        expect(result.status(), expected);
        if (result.principal() != null && result.principal().staffId() != targetId(subject)) {
            stopped.set(true);
            throw new IllegalStateException("FIXTURE_ACTOR_MISMATCH");
        }
        if (before != null && result.principal() != null) {
            var principal = result.principal();
            guard(before.role() == principal.role() && before.authVersion() == principal.authVersion()
                    && before.forced() == principal.mustChangePassword());
            issued.add(principal);
        }
        return result.principal();
    }

    void changePassword(Subject subject, StaffPrincipal actor, String current, String next,
            AuthenticationResult.Status expected) {
        requireWriter(subject, actor, true);
        expect(passwords.change(actor, current, next, next), expected);
    }

    void staleLogin(Subject subject, long staleVersion, Instant now) {
        requireRunning();
        var current = verified(subject);
        if (current != null) {
            synchronized (issued) {
                guard(current.authVersion() > staleVersion && issued.stream().anyMatch(principal ->
                        principal.staffId() == current.id() && principal.authVersion() == staleVersion));
            }
        }
        var result = business.authentication().completeLogin(targetId(subject), staleVersion, true, now);
        expect(result.outcome(), AuthenticationStateRepository.Outcome.CONFLICT);
    }

    SessionService.Handle openSession(Subject subject, StaffPrincipal actor) {
        requireActor(subject, actor);
        return sessions.open(actor);
    }

    SessionStatus validateSession(Subject subject, StaffPrincipal actor, SessionService.Handle handle) {
        requireActor(subject, actor);
        var status = sessions.validate(handle, actor, false);
        // SessionService also invalidates on infrastructure failure. Check pool health before recording a denial.
        requireRunning();
        return status;
    }

    StaffAccount account(Subject subject) {
        requireRunning();
        try {
            var account = business.staff().findById(targetId(subject)).orElse(null);
            fixture.require(subject, account);
            return account;
        } catch (RuntimeException failure) {
            stopped.set(true);
            throw failure;
        }
    }

    void create(StaffPrincipal actor, String name, String password, StaffManagementResult.Status expected) {
        create(Subject.CREATED, actor, name, password, expected);
    }

    void create(Subject target, StaffPrincipal actor, String name, String password, StaffManagementResult.Status expected) {
        requireWriter(Subject.ADMIN, actor, false);
        if (verification != null) {
            guard(target != Subject.ADMIN);
            if (expected == StaffManagementResult.Status.DUPLICATE_LOGIN) verified(target);
            else {
                try { guard(verification.find(fixture.login(target)).isEmpty()); }
                catch (SQLException failure) { throw rejectFixture(); }
            }
        }
        expect(management.create(actor, fixture.login(target), name, StaffRole.STAFF,
                password, password, null), expected);
        if (verification != null && expected == StaffManagementResult.Status.SUCCESS) {
            try {
                var row = verification.find(fixture.login(target)).orElseThrow(this::rejectFixture);
                guard(row.active() && row.forced() && row.role() == StaffRole.STAFF && name.equals(row.name())
                        && row.failures() == 0 && row.lockedUntil() == null && row.version() == 1 && row.authVersion() == 1);
                fixture.register(target, row);
            } catch (SQLException | RuntimeException failure) { throw rejectFixture(); }
        }
    }

    void rename(StaffPrincipal actor, Subject target, long version, String name, StaffManagementResult.Status expected) {
        rename(Subject.ADMIN, actor, target, version, name, expected);
    }

    void rename(Subject operator, StaffPrincipal actor, Subject target, long version, String name,
            StaffManagementResult.Status expected) {
        requireWriter(operator, actor, false);
        verifyVersion(target, version, expected);
        expect(management.rename(actor, targetId(target), version, name, null), expected);
    }

    void changeRole(StaffPrincipal actor, Subject target, long version, StaffRole role, StaffManagementResult.Status expected) {
        requireWriter(Subject.ADMIN, actor, false);
        verifyVersion(target, version, expected);
        expect(management.changeRole(actor, targetId(target), version, role, null), expected);
    }

    void deactivate(Subject operator, StaffPrincipal actor, Subject target, long version, StaffManagementResult.Status expected) {
        requireWriter(operator, actor, false);
        verifyVersion(target, version, expected);
        expect(management.deactivate(actor, targetId(target), version, null), expected);
    }

    void reactivate(StaffPrincipal actor, Subject target, long version, String password, StaffManagementResult.Status expected) {
        requireWriter(Subject.ADMIN, actor, false);
        verifyVersion(target, version, expected);
        expect(management.reactivate(actor, targetId(target), version, password, password, null), expected);
    }

    void reset(StaffPrincipal actor, Subject target, long version, String password, StaffManagementResult.Status expected) {
        requireWriter(Subject.ADMIN, actor, false);
        verifyVersion(target, version, expected);
        expect(management.reset(actor, targetId(target), version, password, password, null), expected);
    }

    StaffManagementResult.Status compete(Subject operator, StaffPrincipal actor, Subject target, long version,
            CyclicBarrier ready) throws Exception {
        requireWriter(operator, actor, false);
        verifyVersion(target, version, StaffManagementResult.Status.SUCCESS);
        ready.await(5, TimeUnit.SECONDS);
        var status = management.deactivate(actor, targetId(target), version, null);
        if (status != StaffManagementResult.Status.SUCCESS && status != StaffManagementResult.Status.DENIED
                && status != StaffManagementResult.Status.ROLLED_BACK) throw rejectFixture();
        return status;
    }

    private Imp02CdDatabaseVerification.Staff verified(Subject subject) {
        if (verification == null) return null;
        try {
            var row = verification.find(fixture.login(subject)).orElseThrow(this::rejectFixture);
            guard(row.id() == targetId(subject) && row.login().equals(fixture.login(subject)));
            return row;
        } catch (SQLException failure) { throw rejectFixture(); }
    }

    private void verifyVersion(Subject target, long supplied, StaffManagementResult.Status expected) {
        var row = verified(target);
        if (row != null) guard(expected == StaffManagementResult.Status.CONFLICT
                ? supplied > 0 && supplied < row.version() : supplied == row.version());
    }

    private void requireWriter(Subject subject, StaffPrincipal actor, boolean passwordChange) {
        requireActor(subject, actor);
        var row = verified(subject);
        if (row != null) {
            guard(issued.contains(actor) && row.active() && row.role() == actor.role()
                    && row.authVersion() == actor.authVersion() && row.forced() == actor.mustChangePassword());
            if (!passwordChange) guard(!row.forced() && row.role() == StaffRole.ADMIN);
        }
    }

    private void guard(boolean condition) {
        if (!condition) throw rejectFixture();
    }

    private IllegalStateException rejectFixture() {
        stopped.set(true);
        return new IllegalStateException("FIXTURE_PRECONDITION_REJECTED");
    }

    private void requireActor(Subject subject, StaffPrincipal actor) {
        requireRunning();
        if (actor == null || actor.staffId() != targetId(subject)) {
            stopped.set(true);
            throw new IllegalStateException("FIXTURE_ACTOR_MISMATCH");
        }
    }

    private long targetId(Subject subject) {
        try {
            return fixture.id(subject);
        } catch (IllegalArgumentException failure) {
            stopped.set(true);
            throw failure;
        }
    }

    private void requireRunning() {
        if (stopped.get()) throw new IllegalStateException("SCENARIO_STOPPED");
        try {
            business.requireHealthy();
        } catch (IllegalStateException failure) {
            stopped.set(true);
            throw failure;
        }
    }

    private <T extends Enum<T>> void expect(T actual, T expected) {
        boolean infrastructure = switch (actual.name()) {
            case "UNAVAILABLE", "INTERNAL_ERROR", "RATE_LIMIT", "BUSY", "NOT_STARTED", "ROLLED_BACK",
                    "COMMIT_UNKNOWN", "COMMITTED_UNSAFE" -> true;
            default -> false;
        };
        if (infrastructure || actual != expected) stopped.set(true);
        if (actual != expected) throw new AssertionError("SCENARIO_OUTCOME expected=" + expected + " actual=" + actual);
        if (!infrastructure) requireRunning();
    }

    static void execute(Driver driver, String password, Imp02CdDatabaseVerification verification, String runId,
            Consumer<String> evidence) throws Exception {
        new Run(driver, password, verification, runId, evidence).execute();
    }

    private static final class Run {
        private static final AuthenticationResult.Status AUTH_OK = AuthenticationResult.Status.SUCCESS;
        private static final AuthenticationResult.Status AUTH_DENIED = AuthenticationResult.Status.AUTH_FAILED;
        private final Driver driver;
        private final String password;
        private final Imp02CdDatabaseVerification verification;
        private final ScenarioClock clock = new ScenarioClock(Instant.now().truncatedTo(ChronoUnit.MILLIS));
        private final PasswordHashService hashes = new PasswordHashService();
        private final SecureRandom random = new SecureRandom();
        private final Fixture fixture;
        private final String runId;
        private final Consumer<String> evidence;
        private final String adminStart = secret();
        private final String adminPassword = secret();
        private final String peerPassword = secret();
        private final String workerStart = secret();
        private final String workerPassword = secret();
        private final String reactivatedPassword = secret();
        private final String resetPassword = secret();
        private final String incorrect = secret();

        Run(Driver driver, String password, Imp02CdDatabaseVerification verification, String runId,
                Consumer<String> evidence) {
            this.driver = driver;
            this.password = password;
            this.verification = verification;
            fixture = new Fixture(runId, Map.of());
            this.runId = runId;
            this.evidence = evidence;
        }

        private String secret() {
            byte[] bytes = new byte[24];
            try { random.nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
            finally { java.util.Arrays.fill(bytes, (byte) 0); }
        }

        void execute() throws Exception {
            phase("BOOTSTRAP", this::bootstrap);
            phase("FIXTURE", this::setup);
            phase("AUTHENTICATION", this::authentication);
            phase("STAFF_MANAGEMENT", this::management);
            phase("COMPETITION", this::competition);
            phase("AUDIT_ROLLBACK", this::auditRollback);
        }

        private void phase(String phase, Phase operation) throws Exception {
            evidence.accept("RUN_ID=" + runId + " PHASE=" + phase + " START");
            try {
                operation.run();
            } catch (Exception | AssertionError | LinkageError failure) {
                evidence.accept("RUN_ID=" + runId + " PHASE=" + phase + " STOPPED");
                throw failure;
            }
            evidence.accept("RUN_ID=" + runId + " PHASE=" + phase + " PASS");
        }

        @FunctionalInterface private interface Phase { void run() throws Exception; }

        private Imp02CdDatabaseCases open(Driver connector) {
            return new Imp02CdDatabaseCases(connector, password, fixture, clock, hashes, verification);
        }

        private Imp02CdDatabaseVerification.Staff read(Subject subject) throws SQLException {
            var row = verification.find(fixture.login(subject)).orElseThrow(() -> new SQLException("FIXTURE_ROW_MISSING"));
            require(row.id() == fixture.id(subject));
            return row;
        }

        private void audit(long cursor, Subject target, Subject actor, String operation, String result, String reason)
                throws SQLException {
            var audits = verification.auditAfter(cursor, fixture.id(target), fixture.id(actor));
            require(audits.size() == 1);
            var entry = audits.getFirst();
            require(operation.equals(entry.operation()) && result.equals(entry.result())
                    && java.util.Objects.equals(reason, entry.reason()));
        }

        private void bootstrap() throws Exception {
            verification.requireEmpty();
            long cursor = verification.watermark();
            String hash = hashes.encode(adminStart);
            var start = new CyclicBarrier(2);
            DatabaseConnectionFactory.Imp02CdBootstrapResult a;
            DatabaseConnectionFactory.Imp02CdBootstrapResult b;
            try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                java.util.concurrent.Callable<DatabaseConnectionFactory.Imp02CdBootstrapResult> registerAdmin = () -> {
                    start.await(5, TimeUnit.SECONDS);
                    return DatabaseConnectionFactory.initializeImp02CdAdministrator(password, driver,
                            fixture.login(ADMIN), "C/D Fixture Administrator", hash, clock);
                };
                java.util.concurrent.Callable<DatabaseConnectionFactory.Imp02CdBootstrapResult> registerPeer = () -> {
                    start.await(5, TimeUnit.SECONDS);
                    return DatabaseConnectionFactory.initializeImp02CdAdministrator(password, driver,
                            fixture.bootstrapAlternateLogin(), "C/D Fixture Administrator", hash, clock);
                };
                var first = workers.submit(registerAdmin);
                var second = workers.submit(registerPeer);
                try {
                    a = first.get(20, TimeUnit.SECONDS);
                    b = second.get(20, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    first.cancel(true);
                    second.cancel(true);
                    throw failure;
                }
                evidence.accept("RUN_ID=" + runId + " BOOTSTRAP_FIRST=" + a.transaction() + "/" + a.cleanup()
                        + " BOOTSTRAP_SECOND=" + b.transaction() + "/" + b.cleanup());
                if (a.cleanup() == DatabaseConnectionFactory.Imp02CdCleanup.FAILED
                        || b.cleanup() == DatabaseConnectionFactory.Imp02CdCleanup.FAILED)
                    throw new DatabaseConnectionFactory.Imp02CdCleanupFailure();
                require(a.cleanup() == DatabaseConnectionFactory.Imp02CdCleanup.VERIFIED
                        && b.cleanup() == DatabaseConnectionFactory.Imp02CdCleanup.VERIFIED);
                var loser = a.transaction() == SUCCESS ? b.transaction() : a.transaction();
                require((a.transaction() == SUCCESS || b.transaction() == SUCCESS)
                        && (loser == DENIED || loser == ROLLED_BACK));
            }
            acceptBootstrapWinner(fixture, verification, a.transaction(), b.transaction());
            require(verification.staffCount() == 1 && verification.adminCount() == 1 && verification.auditCount() == 1);
            audit(cursor, ADMIN, ADMIN, "STAFF_INITIAL_ADMIN", "SUCCESS", null);
        }

        private void setup() throws Exception {
            try (var run = open(driver)) {
                var first = run.login(ADMIN, adminStart, AUTH_OK);
                require(first.mustChangePassword());
                run.changePassword(ADMIN, first, adminStart, adminPassword, AUTH_OK);
                var admin = run.login(ADMIN, adminPassword, AUTH_OK);
                require(!admin.mustChangePassword());
                String peerStart = secret();
                run.create(PEER, admin, "C/D Fixture Peer", peerStart, SUCCESS);
                var peer = run.login(PEER, peerStart, AUTH_OK);
                run.changePassword(PEER, peer, peerStart, peerPassword, AUTH_OK);
                run.changeRole(admin, PEER, read(PEER).version(), StaffRole.ADMIN, SUCCESS);
                run.create(WORKER, admin, "C/D Fixture Worker", workerStart, SUCCESS);
                require(verification.staffCount() == 3 && verification.adminCount() == 2);
            }
        }

        private void authentication() throws Exception {
            try (var run = open(driver)) {
                long cursor = verification.watermark();
                require(run.login(WORKER, workerStart, AUTH_OK).mustChangePassword());
                audit(cursor, WORKER, WORKER, "LOGIN", "SUCCESS", null);
                lockWorker(run);
                long lockUntil = read(WORKER).lockedUntil();
                clock.advanceTo(Instant.ofEpochMilli(lockUntil - 1));
                cursor = verification.watermark();
                run.login(WORKER, workerStart, AUTH_DENIED);
                audit(cursor, WORKER, WORKER, "LOGIN", "FAILURE", "LOCKED");
                clock.advanceTo(Instant.ofEpochMilli(lockUntil));
                cursor = verification.watermark();
                var prior = run.login(WORKER, workerStart, AUTH_OK);
                require(read(WORKER).failures() == 0 && read(WORKER).lockedUntil() == null);
                audit(cursor, WORKER, WORKER, "LOGIN", "SUCCESS", null);
                var session = run.openSession(WORKER, prior);
                require(run.validateSession(WORKER, prior, session) != null);
                cursor = verification.watermark();
                run.changePassword(WORKER, prior, workerStart, workerPassword, AUTH_OK);
                require(!read(WORKER).forced() && read(WORKER).authVersion() == prior.authVersion() + 1
                        && run.validateSession(WORKER, prior, session) == null);
                audit(cursor, WORKER, WORKER, "PASSWORD_CHANGE", "SUCCESS", null);
                cursor = verification.watermark();
                run.login(WORKER, workerStart, AUTH_DENIED);
                audit(cursor, WORKER, WORKER, "LOGIN", "FAILURE", "INVALID_PASSWORD");
                var current = run.login(WORKER, workerPassword, AUTH_OK);
                require(current.authVersion() == prior.authVersion() + 1);
                var before = read(WORKER);
                cursor = verification.watermark();
                run.staleLogin(WORKER, prior.authVersion(), clock.instant());
                require(before.equals(read(WORKER)));
                audit(cursor, WORKER, WORKER, "LOGIN", "FAILURE", "CONFLICT");
            }
        }

        private void lockWorker(Imp02CdDatabaseCases run) throws SQLException {
            for (int count = 1; count <= LoginAttemptPolicy.MAX_FAILURES; count++) {
                long cursor = verification.watermark();
                run.login(WORKER, incorrect, AUTH_DENIED);
                var row = read(WORKER);
                Long expected = count == LoginAttemptPolicy.MAX_FAILURES
                        ? clock.instant().plus(LoginAttemptPolicy.LOCK_DURATION).toEpochMilli() : null;
                require(row.failures() == count && java.util.Objects.equals(row.lockedUntil(), expected));
                audit(cursor, WORKER, WORKER, "LOGIN", "FAILURE", "INVALID_PASSWORD");
            }
        }

        private void management() throws Exception {
            try (var run = open(driver)) {
                var admin = run.login(ADMIN, adminPassword, AUTH_OK);
                var worker = run.login(WORKER, workerPassword, AUTH_OK);
                var session = run.openSession(WORKER, worker);
                long cursor = verification.watermark();
                run.create(admin, "C/D Fixture Created", secret(), SUCCESS);
                audit(cursor, CREATED, ADMIN, "STAFF_CREATE", "SUCCESS", null);
                var registered = read(CREATED);
                cursor = verification.watermark();
                run.create(admin, registered.name(), secret(), DUPLICATE_LOGIN);
                require(registered.equals(read(CREATED)));
                audit(cursor, CREATED, ADMIN, "STAFF_CREATE", "FAILURE", "DUPLICATE_LOGIN");
                cursor = verification.watermark();
                run.rename(admin, CREATED, registered.version(), "C/D Fixture Renamed", SUCCESS);
                var renamed = read(CREATED);
                require("C/D Fixture Renamed".equals(renamed.name()) && renamed.version() == registered.version() + 1
                        && renamed.authVersion() == registered.authVersion());
                audit(cursor, CREATED, ADMIN, "STAFF_RENAME", "SUCCESS", null);
                cursor = verification.watermark();
                run.rename(admin, CREATED, registered.version(), "C/D Fixture Stale Edit", CONFLICT);
                require(renamed.equals(read(CREATED)));
                audit(cursor, CREATED, ADMIN, "STAFF_RENAME", "FAILURE", "CONFLICT");
                cursor = verification.watermark();
                run.changeRole(admin, CREATED, renamed.version(), StaffRole.ADMIN, SUCCESS);
                var promoted = read(CREATED);
                require(promoted.role() == StaffRole.ADMIN && promoted.authVersion() == renamed.authVersion() + 1);
                audit(cursor, CREATED, ADMIN, "STAFF_CHANGE_ROLE", "SUCCESS", null);
                run.changeRole(admin, CREATED, promoted.version(), StaffRole.STAFF, SUCCESS);
                require(read(CREATED).role() == StaffRole.STAFF);
                cursor = verification.watermark();
                run.deactivate(ADMIN, admin, WORKER, read(WORKER).version(), SUCCESS);
                require(!read(WORKER).active() && run.validateSession(WORKER, worker, session) == null);
                audit(cursor, WORKER, ADMIN, "STAFF_DEACTIVATE", "SUCCESS", null);
                cursor = verification.watermark();
                run.login(WORKER, workerPassword, AUTH_DENIED);
                audit(cursor, WORKER, WORKER, "LOGIN", "FAILURE", "INACTIVE");
                cursor = verification.watermark();
                run.reactivate(admin, WORKER, read(WORKER).version(), reactivatedPassword, SUCCESS);
                require(read(WORKER).active() && read(WORKER).forced());
                audit(cursor, WORKER, ADMIN, "STAFF_REACTIVATE", "SUCCESS", null);
                require(run.login(WORKER, reactivatedPassword, AUTH_OK).mustChangePassword());
                lockWorker(run);
                cursor = verification.watermark();
                run.reset(admin, WORKER, read(WORKER).version(), resetPassword, SUCCESS);
                var reset = read(WORKER);
                require(reset.active() && reset.forced() && reset.lockedUntil() == null && reset.failures() == 0);
                audit(cursor, WORKER, ADMIN, "STAFF_RESET_PASSWORD", "SUCCESS", null);
                require(run.login(WORKER, resetPassword, AUTH_OK).mustChangePassword());
                var before = read(ADMIN);
                cursor = verification.watermark();
                run.deactivate(ADMIN, admin, ADMIN, before.version(), DENIED);
                run.changeRole(admin, ADMIN, before.version(), StaffRole.STAFF, DENIED);
                require(before.equals(read(ADMIN)) && verification.watermark() == cursor && verification.adminCount() == 2);
            }
        }

        private void competition() throws Exception {
            var firstPhysical = new AtomicReference<Connection>();
            var secondPhysical = new AtomicReference<Connection>();
            try (var one = open(observePhysical(driver, firstPhysical)); var two = open(observePhysical(driver, secondPhysical));
                    var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                var admin = one.login(ADMIN, adminPassword, AUTH_OK);
                var peer = two.login(PEER, peerPassword, AUTH_OK);
                require(firstPhysical.get() != null && secondPhysical.get() != null
                        && firstPhysical.get() != secondPhysical.get());
                long adminVersion = read(ADMIN).version();
                long peerVersion = read(PEER).version();
                long count = verification.auditCount();
                long cursor = verification.watermark();
                var start = new CyclicBarrier(2);
                var first = workers.submit(() -> one.compete(ADMIN, admin, PEER, peerVersion, start));
                var second = workers.submit(() -> two.compete(PEER, peer, ADMIN, adminVersion, start));
                StaffManagementResult.Status a;
                StaffManagementResult.Status b;
                try {
                    a = first.get(20, TimeUnit.SECONDS);
                    b = second.get(20, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    first.cancel(true);
                    second.cancel(true);
                    throw failure;
                }
                require((a == SUCCESS) != (b == SUCCESS));
                Subject winner = a == SUCCESS ? ADMIN : PEER;
                Subject loser = a == SUCCESS ? PEER : ADMIN;
                require(verification.adminCount() == 1 && read(winner).active() && !read(loser).active()
                        && verification.auditCount() == count + 1);
                audit(cursor, loser, winner, "STAFF_DEACTIVATE", "SUCCESS", null);
            }
        }

        private void auditRollback() throws Exception {
            Subject winner = read(ADMIN).active() ? ADMIN : PEER;
            var before = read(CREATED);
            var fault = new AuditFault(driver, fixture.id(winner), before.id());
            try (var run = open(fault.driver())) {
                var principal = run.login(winner, winner == ADMIN ? adminPassword : peerPassword, AUTH_OK);
                long count = verification.auditCount();
                run.rename(winner, principal, CREATED, before.version(), "C/D Fixture Rollback", ROLLED_BACK);
                require(fault.fired() && before.equals(read(CREATED)) && verification.auditCount() == count);
                require(verification.staffCount() == 4 && verification.adminCount() == 1);
            }
        }
    }

    // Shared by the real bootstrap path and both scripted verification branches.
    static void acceptBootstrapWinner(Fixture fixture, Imp02CdDatabaseVerification verification,
            StaffManagementResult.Status first, StaffManagementResult.Status second) throws SQLException {
        require((first == SUCCESS && (second == DENIED || second == ROLLED_BACK))
                || (second == SUCCESS && (first == DENIED || first == ROLLED_BACK)));
        var firstRow = verification.find(fixture.login(ADMIN));
        var peerRow = verification.find(fixture.bootstrapAlternateLogin());
        require(firstRow.isPresent() ^ peerRow.isPresent());
        var row = firstRow.orElseGet(peerRow::orElseThrow);
        require((first == SUCCESS && row.login().equals(fixture.login(ADMIN)))
                || (second == SUCCESS && row.login().equals(fixture.bootstrapAlternateLogin())));
        fixture.adoptAdministrator(row.login());
        require("C/D Fixture Administrator".equals(row.name()) && row.active() && row.forced()
                && row.role() == StaffRole.ADMIN && row.failures() == 0
                && row.lockedUntil() == null && row.version() == 1 && row.authVersion() == 1);
        fixture.register(ADMIN, row);
    }

    private static Driver observePhysical(Driver driver, AtomicReference<Connection> first) {
        return (Driver) Proxy.newProxyInstance(Driver.class.getClassLoader(), new Class<?>[]{Driver.class},
                (proxy, method, arguments) -> {
                    Object value = invoke(driver, method, arguments);
                    if (method.getName().equals("connect") && value instanceof Connection connection) {
                        first.compareAndSet(null, connection);
                    }
                    return value;
                });
    }

    private static Object invoke(Object target, Method method, Object[] arguments) throws Throwable {
        try { return method.invoke(target, arguments); }
        catch (InvocationTargetException failure) { throw failure.getCause(); }
    }

    /** One fault on the approved success audit for the one rename performed in a fresh pool. */
    static final class AuditFault {
        private final Driver driver;
        private final long actor;
        private final String target;
        private final AtomicBoolean fired = new AtomicBoolean();

        AuditFault(Driver driver, long actor, long target) {
            if (actor <= 0 || target <= 0) throw new IllegalArgumentException("FIXTURE_IDS");
            this.driver = driver;
            this.actor = actor;
            this.target = Long.toString(target);
        }

        boolean fired() { return fired.get(); }

        Driver driver() {
            return (Driver) Proxy.newProxyInstance(Driver.class.getClassLoader(), new Class<?>[]{Driver.class},
                    (proxy, method, arguments) -> {
                        Object value = invoke(driver, method, arguments);
                        return method.getName().equals("connect") && value instanceof Connection connection
                                ? connection(connection) : value;
                    });
        }

        private Connection connection(Connection targetConnection) {
            return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                    (proxy, method, arguments) -> {
                        Object value = invoke(targetConnection, method, arguments);
                        return method.getName().equals("prepareStatement") && method.getParameterCount() == 1
                                && StaffManagementSql.SUCCESS.equals(arguments[0]) && value instanceof PreparedStatement statement
                                ? audit(statement) : value;
                    });
        }

        private PreparedStatement audit(PreparedStatement statement) {
            Object[] values = new Object[5];
            return (PreparedStatement) Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                    new Class<?>[]{PreparedStatement.class}, (proxy, method, arguments) -> {
                        String methodName = method.getName();
                        if (methodName.equals("executeUpdate") && method.getParameterCount() == 0
                                && Long.valueOf(actor).equals(values[2]) && "STAFF_RENAME".equals(values[3])
                                && target.equals(values[4]) && fired.compareAndSet(false, true)) {
                            throw new SQLException("IMP02CD_FIXED_AUDIT_FAULT");
                        }
                        Object value = invoke(statement, method, arguments);
                        if (methodName.equals("clearParameters")) java.util.Arrays.fill(values, null);
                        if ((methodName.equals("setLong") || methodName.equals("setString"))
                                && arguments[0] instanceof Integer index && index > 0 && index < values.length) {
                            values[index] = arguments[1];
                        }
                        return value;
                    });
        }

    }

    @Override public void close() {
        stopped.set(true);
        business.close();
    }
}
