package jp.jobridge.attendance.service;

import java.time.*;
import java.util.*;
import jp.jobridge.attendance.dto.AttendanceManagementResult.Status;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.ReportRepository;
import jp.jobridge.attendance.security.StaffPrincipal;
import org.junit.jupiter.api.Test;
import static jp.jobridge.attendance.service.AttendanceQueryAssemblerTests.*;
import static jp.jobridge.attendance.service.AttendanceQueryServiceTests.*;
import static org.junit.jupiter.api.Assertions.*;

class ReportQueryServiceTests {
    private static final ReportCriteria Q = new ReportCriteria(DAY, DAY, null);

    /** Reuse the proven DB-free IMP-06 clock and staff fixture; exercise real sessions. */
    private static final class Fake implements ReportRepository {
        List<UserEvidence> data = List.of();
        Status status = Status.READY;
        int calls;
        boolean fail;
        Runnable after = () -> {};
        StaffPrincipal lastActor;
        ReportCriteria lastCriteria;
        LocalDate lastDate;
        Instant lastRequested;
        public Read read(StaffPrincipal actor, ReportCriteria criteria, LocalDate referenceDate, Instant requested) {
            calls++;
            lastActor = actor; lastCriteria = criteria; lastDate = referenceDate; lastRequested = requested;
            if (fail) throw new IllegalStateException("fictional");
            after.run();
            return new Read(status, data);
        }
    }
    private static final class Fixture {
        final MutableClock clock = new MutableClock();
        final StaffPrincipal actor;
        final Staff staff;
        final SessionService sessions;
        final SessionService.Handle handle;
        final Fake repo = new Fake();
        final ReportQueryService service;
        Fixture() { this(StaffRole.STAFF, false); }
        Fixture(StaffRole role, boolean forced) {
            actor = new StaffPrincipal(1, role, 1, forced);
            staff = new Staff(actor);
            sessions = new SessionService(staff, clock);
            handle = sessions.open(actor);
            service = new ReportQueryService(repo, sessions, clock);
        }
        jp.jobridge.attendance.dto.ReportSnapshot report(ReportCriteria q) {
            return service.getPeriodReport(handle, actor, q);
        }
    }

    @Test void deniedBeforeRead() {
        var f = new Fixture();
        assertEquals(Status.DENIED, f.service.getPeriodReport(f.handle, null, Q).status());
        assertEquals(Status.DENIED, f.service.getPeriodReport(null, f.actor, Q).status());
        assertEquals(0, f.repo.calls);
    }
    @Test void invalidSessionDenied() {
        var f = new Fixture();
        f.sessions.invalidate(f.handle);
        assertEquals(Status.DENIED, f.report(Q).status());
        assertEquals(0, f.repo.calls);
    }
    @Test void authorizedReadyEmpty() {
        for (var role : List.of(StaffRole.ADMIN, StaffRole.STAFF)) {
            var f = new Fixture(role, false);
            f.clock.advance(540);
            var result = f.report(Q);
            assertEquals(Status.READY, result.status());
            assertEquals(f.clock.now, result.obtainedAt());
            assertEquals(0, result.aggregate().facility().usageDays());
            assertEquals(f.actor, f.repo.lastActor);
            assertEquals(Q, f.repo.lastCriteria);
            assertEquals(DAY, f.repo.lastDate);
            assertEquals(f.clock.now, f.repo.lastRequested);
            assertTrue(f.sessions.validate(f.handle, f.actor, false).warning());
            f.clock.advance(60);
            assertEquals(Status.DENIED, f.report(Q).status());
            assertEquals(1, f.repo.calls);
        }
    }
    @Test void unavailableNoFallback() {
        var f = new Fixture();
        var service = new ReportQueryService(null, f.sessions, f.clock);
        assertFalse(service.available());
        var result = service.getPeriodReport(f.handle, f.actor, Q);
        assertEquals(Status.UNAVAILABLE, result.status());
        assertNull(result.aggregate());
    }
    @Test void repositoryFailureNotZero() {
        var f = new Fixture();
        f.repo.status = Status.UNAVAILABLE;
        var result = f.report(Q);
        assertEquals(Status.UNAVAILABLE, result.status());
        assertNull(result.aggregate());
        f.repo.fail = true;
        assertEquals(Status.INTERNAL_ERROR, f.report(Q).status());
    }
    @Test void revokedAfterReadNoData() {
        for (boolean disabled : List.of(false, true)) {
            var f = new Fixture();
            f.repo.data = List.of(new ReportRepository.UserEvidence(user(1,null,UserStatus.ACTIVE),
                    List.of(),List.of(),List.of(),List.of()));
            f.repo.after = () -> { if (disabled) f.staff.active = false; else f.staff.auth = 2; };
            var result = f.report(Q);
            assertEquals(Status.DENIED, result.status());
            assertNull(result.aggregate());
            assertTrue(result.users().isEmpty());
            assertEquals(1, f.repo.calls);
        }
    }
    @Test void malformedScopeAndMissingUserNotReady() {
        var f = new Fixture();
        var selected = new ReportCriteria(DAY, DAY, 1L);
        assertEquals(Status.INPUT_INVALID, f.report(selected).status());
        assertEquals(Status.INPUT_INVALID, f.report(null).status());
        var wrong = new ReportRepository.UserEvidence(user(2,null,UserStatus.ACTIVE),
                List.of(),List.of(),List.of(),List.of());
        f.repo.data = List.of(wrong);
        assertEquals(Status.INTERNAL_ERROR, f.report(selected).status());
        assertThrows(IllegalArgumentException.class, () ->
                new ReportRepository.Read(Status.UNAVAILABLE,List.of(wrong)));
    }
    @Test void forcedPasswordDenied() {
        var f = new Fixture(StaffRole.STAFF, true);
        assertEquals(Status.DENIED, f.report(Q).status());
        assertEquals(0, f.repo.calls);
    }
}
