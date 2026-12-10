package jp.jobridge.attendance.security;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AuthenticationAdmissionControlTests {
    @Test void a10BoundsParallelWorkAndReleasesPermits() throws Exception {
        var tick = new AtomicLong();
        var queued = new CountDownLatch(12);
        var replacementQueued = new CountDownLatch(1);
        var releaseWaiters = new CountDownLatch(1);
        var activeSlots = new Semaphore(12, true) {
            @Override public boolean tryAcquire(long timeout, TimeUnit unit) throws InterruptedException {
                assertEquals(250, unit.toMillis(timeout));
                if (super.tryAcquire(0, TimeUnit.MILLISECONDS)) return true;
                if (queued.getCount() == 0) replacementQueued.countDown();
                queued.countDown();
                assertTrue(releaseWaiters.await(5, TimeUnit.SECONDS), "Waiter release timed out");
                return false;
            }
        };
        var control = control(tick, activeSlots, event -> {});
        var active = new ArrayList<AuthenticationAdmissionControl.Permit>();
        var workers = Executors.newFixedThreadPool(12);
        try {
            for (int i = 0; i < 12; i++) active.add(control.acquire());
            var interrupted = new CountDownLatch(1);
            var first = workers.submit(() -> {
                assertBusy(control);
                if (Thread.currentThread().isInterrupted()) interrupted.countDown();
            });
            var waiting = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 11; i++) waiting.add(workers.submit(() -> assertBusy(control)));
            assertTrue(queued.await(3, TimeUnit.SECONDS));
            assertRateLimit(control);
            tick.set(TimeUnit.SECONDS.toNanos(1));
            assertBusy(control);
            assertTrue(first.cancel(true));
            assertTrue(interrupted.await(3, TimeUnit.SECONDS));
            var replacement = workers.submit(() -> assertBusy(control));
            assertTrue(replacementQueued.await(3, TimeUnit.SECONDS));
            releaseWaiters.countDown();
            replacement.get(3, TimeUnit.SECONDS);
            for (var waiter : waiting) waiter.get(3, TimeUnit.SECONDS);
        } finally {
            releaseWaiters.countDown();
            workers.shutdownNow();
            active.forEach(AuthenticationAdmissionControl.Permit::close);
            assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS));
        }
        active.forEach(AuthenticationAdmissionControl.Permit::close);
        assertEquals(12, activeSlots.availablePermits());
        tick.set(TimeUnit.SECONDS.toNanos(2));
        assertThrows(IllegalStateException.class, () -> {
            try (var permit = control.acquire()) { throw new IllegalStateException(); }
        });
        assertEquals(12, activeSlots.availablePermits());
    }

    @Test void a10RealSemaphoreTimesOutAndRecovers() {
        var tick = new AtomicLong();
        var control = new AuthenticationAdmissionControl(tick::get);
        var active = new ArrayList<AuthenticationAdmissionControl.Permit>();
        try {
            for (int i = 0; i < 12; i++) active.add(control.acquire());
            long started = System.nanoTime();
            assertBusy(control);
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(elapsedMs >= 200 && elapsedMs < 3_000);
        } finally {
            active.forEach(AuthenticationAdmissionControl.Permit::close);
        }
        try (var permit = control.acquire()) { assertNotNull(permit); }
    }

    @Test void a11RefillsTwelvePerSecondWithBurstTwentyFour() {
        var tick = new AtomicLong();
        var control = new AuthenticationAdmissionControl(tick::get);
        for (int i = 0; i < 24; i++) control.acquire().close();
        assertRateLimit(control);
        tick.set(1_000_000_000L);
        for (int i = 0; i < 12; i++) control.acquire().close();
        assertRateLimit(control);
    }

    @Test void a11AuditAggregatesConcurrentReasonsAndSuppressesUntilBoundary() throws Exception {
        var tick = new AtomicLong();
        var events = new ArrayList<AuthenticationAdmissionControl.AuditEvent>();
        var control = control(tick, noSlots(), events::add);
        for (int i = 0; i < 24; i++) assertBusy(control);
        try (var workers = Executors.newFixedThreadPool(4)) {
            var refusals = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 16; i++) refusals.add(workers.submit(() -> assertRateLimit(control)));
            for (var refusal : refusals) refusal.get(3, TimeUnit.SECONDS);
        }
        tick.set(TimeUnit.SECONDS.toNanos(60) - 1);
        assertBusy(control);
        tick.set(-1);
        assertBusy(control);
        assertEquals(1, events.size());
        tick.set(TimeUnit.SECONDS.toNanos(60));
        assertBusy(control);
        assertEquals(List.of(
                new AuthenticationAdmissionControl.AuditEvent(Instant.EPOCH, 0, 1),
                new AuthenticationAdmissionControl.AuditEvent(Instant.EPOCH, 16, 26)), events);
        assertEquals("AUTH_ADMISSION_REJECTED RATE_LIMIT=16 BUSY=26 time=1970-01-01T00:00:00Z",
                events.getLast().toString());
    }

    @Test void a11AuditFailureDoesNotPermitRequestsOrBypassFrequencyLimit() {
        var tick = new AtomicLong();
        var writes = new AtomicLong();
        var control = control(tick, noSlots(), event -> {
            writes.incrementAndGet();
            throw new IllegalStateException("synthetic sink failure");
        });
        for (int i = 0; i < 24; i++) assertBusy(control);
        assertRateLimit(control);
        assertEquals(1, writes.get());
        tick.set(TimeUnit.SECONDS.toNanos(60));
        assertBusy(control);
        assertEquals(2, writes.get());
    }

    private AuthenticationAdmissionControl control(AtomicLong tick, Semaphore slots,
            Consumer<AuthenticationAdmissionControl.AuditEvent> sink) {
        return new AuthenticationAdmissionControl(tick::get, slots,
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), sink);
    }

    private Semaphore noSlots() {
        return new Semaphore(0) {
            @Override public boolean tryAcquire(long timeout, TimeUnit unit) { return false; }
        };
    }

    private void assertBusy(AuthenticationAdmissionControl control) {
        assertEquals(AuthenticationAdmissionControl.Rejection.BUSY,
                assertThrows(AuthenticationAdmissionControl.Rejected.class, control::acquire).reason());
    }

    private void assertRateLimit(AuthenticationAdmissionControl control) {
        assertEquals(AuthenticationAdmissionControl.Rejection.RATE_LIMIT,
                assertThrows(AuthenticationAdmissionControl.Rejected.class, control::acquire).reason());
    }
}
