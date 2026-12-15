package jp.jobridge.attendance.security;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jp.jobridge.attendance.model.StaffAccount;
import jp.jobridge.attendance.model.StaffRole;
import jp.jobridge.attendance.model.UserStatus;
import jp.jobridge.attendance.repository.StaffRepository;
import jp.jobridge.attendance.service.SessionService;
import jp.jobridge.attendance.service.UserChangePolicy;
import jp.jobridge.attendance.security.UserRegistrationTokenStore.*;
import static jp.jobridge.attendance.security.UserRegistrationTokenStore.Status.*;
import static jp.jobridge.attendance.service.UserChangePolicy.Confirmation.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserRegistrationTokenStoreTests {
    private static final StaffPrincipal ACTOR = new StaffPrincipal(1, StaffRole.STAFF, 2, false);
    private static final LocalDate DAY = LocalDate.of(2026, 12, 15);
    private static final UserChangePolicy.Input INPUT = new UserChangePolicy.Input("架空利用者", null, DAY, null, UserStatus.ACTIVE);
    private static final Binding CREATE = new Binding(Operation.CREATE, 0, 0, INPUT, null, Set.of());
    private static final Binding DUPLICATE = new Binding(Operation.CREATE, 0, 0, INPUT, null, Set.of(DUPLICATE_NAME));
    private final MutableClock clock = new MutableClock();
    private final StaffRepository repo = mock(StaffRepository.class);
    private final SessionService sessions = new SessionService(repo, clock);
    private final SessionService.Handle handle = sessions.open(ACTOR);
    private final UserRegistrationTokenStore store = new UserRegistrationTokenStore(sessions, handle, ACTOR, clock);

    private static final class MutableClock extends Clock {
        private Instant time = Instant.parse("2026-12-15T00:00:00Z");
        void advance(long seconds) { time = time.plusSeconds(seconds); }
        @Override public Instant instant() { return time; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(time, zone); }
    }
    private String issue() {
        Issued issued = store.issue(handle, ACTOR);
        assertEquals(ISSUED, issued.status());
        return issued.token();
    }
    private Claim claim(String token) {
        assertEquals(READY, store.inspect(handle, ACTOR, token, CREATE).status());
        Decision decision = store.claim(handle, ACTOR, token, CREATE);
        assertEquals(CLAIMED, decision.status());
        return decision.claim();
    }
    private static Binding edit(long id, long version, LocalDate day, Set<UserChangePolicy.Confirmation> reasons) {
        return new Binding(Operation.UPDATE, id, version, INPUT, day, reasons);
    }
    @Test void usrT43SequentialDuplicateReturnsOnlyExistingResult() {
        String token = issue();
        Claim claim = claim(token);
        assertEquals(PROCESSING, store.claim(handle, ACTOR, token, CREATE).status());
        store.complete(claim, 9);
        var replay = store.claim(handle, ACTOR, token, CREATE);
        assertEquals(COMPLETED, replay.status());
        assertEquals(Long.valueOf(9), replay.userId());
        assertNull(replay.claim());
        assertThrows(IllegalStateException.class, () -> store.complete(claim, 10));
    }
    @Test void usrT44ConcurrentClaimOnlyOneWinner() throws Exception {
        String token = issue();
        assertEquals(READY, store.inspect(handle, ACTOR, token, CREATE).status());
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Status> task = () -> {
                ready.countDown();
                if (!start.await(3, TimeUnit.SECONDS)) throw new IllegalStateException();
                return store.claim(handle, ACTOR, token, CREATE).status();
            };
            var first = executor.submit(task);
            var second = executor.submit(task);
            try { assertTrue(ready.await(2, TimeUnit.SECONDS)); }
            finally { start.countDown(); }
            assertEquals(Set.of(CLAIMED, PROCESSING), Set.of(first.get(3, TimeUnit.SECONDS), second.get(3, TimeUnit.SECONDS)));
        }
    }
    @Test void usrT45DifferentInputRejectedBeforeAndAfterCompletion() {
        String token = issue();
        Claim claim = claim(token);
        var changed = new Binding(Operation.CREATE, 0, 0,
                new UserChangePolicy.Input("別名", null, DAY, null, UserStatus.ACTIVE), null, Set.of());
        assertEquals(MISMATCH, store.claim(handle, ACTOR, token, changed).status());
        store.complete(claim, 9);
        assertEquals(MISMATCH, store.inspect(handle, ACTOR, token, changed).status());
    }
    @Test void usrT46OtherSessionActorAndAuthVersionRejected() {
        String token = issue();
        assertEquals(DENIED, store.inspect(sessions.open(ACTOR), ACTOR, token, CREATE).status());
        for (var actor : List.of(new StaffPrincipal(2, StaffRole.STAFF, 2, false),
                new StaffPrincipal(1, StaffRole.STAFF, 3, false), new StaffPrincipal(1, StaffRole.ADMIN, 2, false),
                new StaffPrincipal(1, StaffRole.STAFF, 2, true))) {
            assertEquals(DENIED, store.inspect(handle, actor, token, CREATE).status());
        }
        assertEquals(DENIED, store.inspect(handle, null, token, CREATE).status());
        clock.advance(600);
        assertEquals(EXPIRED_OR_MISSING, store.inspect(handle, ACTOR, token, CREATE).status());
    }
    @Test void usrT65Random32BytesCapacityAndExactExpiry() {
        var tokens = new java.util.HashSet<String>();
        for (int i = 0; i < 10; i++) {
            String token = issue();
            assertEquals(43, token.length());
            assertEquals(32, Base64.getUrlDecoder().decode(token).length);
            assertTrue(tokens.add(token));
        }
        assertEquals(CAPACITY, store.issue(handle, ACTOR).status());
        clock.advance(599);
        assertEquals(READY, store.inspect(handle, ACTOR, tokens.iterator().next(), CREATE).status());
        assertEquals(CAPACITY, store.issue(handle, ACTOR).status());
        clock.advance(1);
        assertEquals(EXPIRED_OR_MISSING, store.inspect(handle, ACTOR, tokens.iterator().next(), CREATE).status());
        assertNotNull(issue());
    }
    @Test void usrT66ProcessingPastExpiryNeverReusedButCanSettle() {
        String token = issue(); Claim claim = claim(token);
        clock.advance(600);
        assertEquals(EXPIRED_OR_MISSING, store.claim(handle, ACTOR, token, CREATE).status());
        store.complete(claim, 9);
        assertEquals(EXPIRED_OR_MISSING, store.inspect(handle, ACTOR, token, CREATE).status());
    }
    @Test void usrT67ProcessingEntriesNotEvictedAtCapacityOrExpiry() {
        var claims = new java.util.ArrayList<Claim>();
        for (int i = 0; i < 10; i++) claims.add(claim(issue()));
        assertEquals(CAPACITY, store.issue(handle, ACTOR).status());
        clock.advance(600);
        assertEquals(CAPACITY, store.issue(handle, ACTOR).status());
        store.markRolledBack(claims.get(0));
        assertNotNull(issue());
        assertEquals(CAPACITY, store.issue(handle, ACTOR).status());
    }
    @Test void usrT73UnknownInvalidatesHandleAndClosesStore() {
        when(repo.findById(1)).thenReturn(Optional.of(new StaffAccount(1, "test", "架空職員", "synthetic-hash",
                StaffRole.STAFF, true, false, 0, null, 2, 1, 0, 0)));
        assertNotNull(sessions.validate(handle, ACTOR, false));
        String token = issue(); Claim claim = claim(token);
        String other = issue();
        store.markUnknown(claim);
        assertNull(sessions.validate(handle, ACTOR, false));
        assertEquals(CLOSED, store.claim(handle, ACTOR, token, CREATE).status());
        assertEquals(CLOSED, store.inspect(handle, ACTOR, other, CREATE).status());
        assertEquals(CLOSED, store.issue(handle, ACTOR).status());
        assertThrows(IllegalStateException.class, () -> store.complete(claim, 9));
    }
    @Test void usrT35ConfirmationRequiredBeforeClaim() {
        String token = issue();
        assertEquals(INVALID_STATE, store.confirm(handle, ACTOR, token, DUPLICATE).status());
        assertEquals(INVALID_STATE, store.claim(handle, ACTOR, token, DUPLICATE).status());
        assertEquals(CONFIRMATION_REQUIRED, store.inspect(handle, ACTOR, token, DUPLICATE).status());
        assertEquals(CONFIRMATION_REQUIRED, store.claim(handle, ACTOR, token, DUPLICATE).status());
        assertEquals(MISMATCH, store.confirm(handle, ACTOR, token, CREATE).status());
        assertEquals(CONFIRMED, store.confirm(handle, ACTOR, token, DUPLICATE).status());
        assertEquals(CLAIMED, store.claim(handle, ACTOR, token, DUPLICATE).status());
    }
    @Test void usrT64T88T89ConfirmationBoundToTargetVersionDateAndReason() {
        String token = issue();
        Binding original = edit(9, 2, DAY, Set.of(STATUS_CHANGE));
        assertEquals(CONFIRMATION_REQUIRED, store.inspect(handle, ACTOR, token, original).status());
        assertEquals(CONFIRMED, store.confirm(handle, ACTOR, token, original).status());
        for (Binding changed : List.of(edit(10, 2, DAY, Set.of(STATUS_CHANGE)), edit(9, 3, DAY, Set.of(STATUS_CHANGE)),
                edit(9, 2, DAY.plusDays(1), Set.of(STATUS_CHANGE)), edit(9, 2, DAY, Set.of(DUPLICATE_NAME)), CREATE)) {
            assertEquals(MISMATCH, store.claim(handle, ACTOR, token, changed).status());
        }
        Claim claim = store.claim(handle, ACTOR, token, original).claim();
        assertThrows(IllegalArgumentException.class, () -> store.complete(claim, 10));
        store.complete(claim, 9);
        assertEquals(COMPLETED, store.inspect(handle, ACTOR, token, original).status());
    }
    @Test void usrT68RollbackTerminalAndExplicitNewOperationPossible() {
        String token = issue(); Claim claim = claim(token);
        store.markRolledBack(claim);
        assertEquals(ROLLED_BACK, store.claim(handle, ACTOR, token, CREATE).status());
        assertThrows(IllegalStateException.class, () -> store.complete(claim, 9));
        assertNotNull(claim(issue()));
    }
    @Test void usrT78T96InvalidatedStoreCannotBeReopened() {
        String token = issue(); Claim claim = claim(token);
        store.invalidate();
        assertEquals(CLOSED, store.issue(handle, ACTOR).status());
        store.complete(claim, 9);
        assertEquals(CLOSED, store.inspect(handle, ACTOR, token, CREATE).status());
    }
    @Test void supplementalClockReversalFailsClosed() {
        String token = issue();
        clock.advance(-1);
        assertEquals(CLOSED, store.inspect(handle, ACTOR, token, CREATE).status());
        clock.advance(1);
        assertEquals(CLOSED, store.issue(handle, ACTOR).status());
    }
    @Test void supplementalBindingRequiresNormalizedInputAndRedactsDiagnostics() {
        assertThrows(IllegalArgumentException.class, () -> new Binding(Operation.CREATE, 1, 0, INPUT, null, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new Binding(Operation.CREATE, 0, 0,
                new UserChangePolicy.Input(" 架空利用者", null, DAY, null, UserStatus.ACTIVE), null, Set.of()));
        String token = issue(); Claim claim = claim(token);
        assertFalse(CREATE.toString().contains(INPUT.name()));
        assertFalse(new Issued(ISSUED, token).toString().contains(token));
        assertFalse(new Decision(CLAIMED, claim, 9999L).toString().contains("9999"));
    }
}
