package jp.jobridge.attendance.security;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

public final class AuthenticationAdmissionControl {
    public enum Rejection { RATE_LIMIT, BUSY }

    private final Semaphore admitted = new Semaphore(24);
    private final Semaphore active;
    private final LongSupplier ticker;
    private final RejectionAudit audit;
    private long refillAt;
    private double tokens = 24;

    public AuthenticationAdmissionControl() {
        this(System::nanoTime);
    }

    public AuthenticationAdmissionControl(Clock clock, Consumer<AuditEvent> output) {
        this(System::nanoTime, new Semaphore(12, true), clock, output);
    }

    AuthenticationAdmissionControl(LongSupplier ticker) {
        this(ticker, new Semaphore(12, true), Clock.systemUTC(),
                event -> System.getLogger(AuthenticationAdmissionControl.class.getName())
                        .log(System.Logger.Level.WARNING, event.toString()));
    }

    AuthenticationAdmissionControl(LongSupplier ticker, Semaphore active, Clock clock,
            Consumer<AuditEvent> output) {
        this.ticker = ticker;
        this.active = active;
        audit = new RejectionAudit(clock, output);
        refillAt = ticker.getAsLong();
    }

    public Permit acquire() {
        if (!takeToken()) throw reject(Rejection.RATE_LIMIT);
        if (!admitted.tryAcquire()) throw reject(Rejection.BUSY);
        boolean acquired = false;
        try {
            acquired = active.tryAcquire(250, TimeUnit.MILLISECONDS);
            if (acquired) return new Permit();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            if (!acquired) admitted.release();
        }
        throw reject(Rejection.BUSY);
    }

    private Rejected reject(Rejection reason) {
        audit.record(reason);
        return new Rejected(reason);
    }

    public record AuditEvent(Instant time, long rateLimit, long busy) {
        @Override
        public String toString() {
            return "AUTH_ADMISSION_REJECTED RATE_LIMIT=" + rateLimit + " BUSY=" + busy + " time=" + time;
        }
    }

    private final class RejectionAudit {
        private static final long INTERVAL = TimeUnit.SECONDS.toNanos(60);
        private final Clock clock;
        private final Consumer<AuditEvent> output;
        private long rateLimit;
        private long busy;
        private long lastOutput;
        private boolean attempted;
        private boolean emitting;

        private RejectionAudit(Clock clock, Consumer<AuditEvent> output) {
            this.clock = clock;
            this.output = output;
        }

        void record(Rejection reason) {
            long rate;
            long load;
            synchronized (this) {
                if (reason == Rejection.RATE_LIMIT && rateLimit < Long.MAX_VALUE) rateLimit++;
                if (reason == Rejection.BUSY && busy < Long.MAX_VALUE) busy++;
                long now = ticker.getAsLong();
                if (emitting || (attempted && now - lastOutput < INTERVAL)) return;
                attempted = true;
                emitting = true;
                lastOutput = now;
                rate = rateLimit;
                load = busy;
                rateLimit = 0;
                busy = 0;
            }
            try {
                output.accept(new AuditEvent(clock.instant(), rate, load));
            } catch (RuntimeException unavailable) {
                // Drop this snapshot. An unavailable audit sink cannot change admission.
            } finally {
                synchronized (this) {
                    long completed = ticker.getAsLong();
                    if (completed - lastOutput > 0) lastOutput = completed;
                    emitting = false;
                }
            }
        }
    }

    private synchronized boolean takeToken() {
        long now = ticker.getAsLong();
        long elapsed = now - refillAt;
        if (elapsed > 0) {
            tokens = Math.min(24, tokens + elapsed * (12.0 / 1_000_000_000));
            refillAt = now;
        }
        if (tokens < 1) return false;
        tokens--;
        return true;
    }

    public final class Permit implements AutoCloseable {
        private boolean closed;

        private Permit() {}

        @Override
        public synchronized void close() {
            if (closed) return;
            closed = true;
            active.release();
            admitted.release();
        }
    }

    public static final class Rejected extends RuntimeException {
        private final Rejection reason;

        private Rejected(Rejection reason) {
            super(reason.name());
            this.reason = reason;
        }

        public Rejection reason() { return reason; }
    }
}
