package jp.jobridge.attendance.security;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import jp.jobridge.attendance.model.LoginAttemptState;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class UnknownLoginAttemptTrackerTests {
    @Test void a12BoundsCapacityAndTracksConcurrentFailures() throws Exception {
        var tracker = new UnknownLoginAttemptTracker();
        var now = Instant.EPOCH;
        try (var executor = Executors.newFixedThreadPool(8)) {
            var requests = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 8; i++) {
                requests.add(executor.submit(() -> tracker.recordFailure("fictional", now)));
            }
            for (var request : requests) request.get(2, TimeUnit.SECONDS);
        }
        Map<?, ?> attempts = attempts(tracker);
        Object key = attempts.keySet().iterator().next();
        Object locked = attempts.get(key);
        assertEquals(new LoginAttemptState(5, now.plusSeconds(300)), state(locked));
        for (int i = 0; i < 1023; i++) tracker.recordFailure("fictional-" + i, now);
        Object anotherKey = attempts.keySet().stream().filter(candidate -> !candidate.equals(key))
                .findFirst().orElseThrow();
        Object anotherEntry = attempts.get(anotherKey);
        assertEquals(1024, attempts.size());
        var atCapacity = Map.copyOf(attempts);
        tracker.recordFailure("overflow", now.plusSeconds(60));
        assertEquals(atCapacity, attempts);
        assertSame(locked, attempts.get(key));
        assertSame(anotherEntry, attempts.get(anotherKey));
        assertEquals(1, state(anotherEntry).failedCount());
        assertEquals(0, attempts.values().stream().filter(entry -> entry != locked && entry != anotherEntry)
                .filter(entry -> !state(entry).equals(new LoginAttemptState(1, null))).count());
        tracker.recordFailure("fictional", now.plusSeconds(60));
        assertSame(locked, attempts.get(key));
        assertEquals(new LoginAttemptState(5, now.plusSeconds(300)), state(attempts.get(key)));
        tracker.recordFailure("fictional", now.plusSeconds(300));
        assertEquals(new LoginAttemptState(1, null), state(attempts.get(key)));
        assertEquals(1024, attempts.size());
        assertFalse(attempts.containsKey("fictional"));
        var beforeExpiry = Map.copyOf(attempts);
        tracker.recordFailure("overflow", now.plusSeconds(599));
        assertEquals(beforeExpiry, attempts);
        tracker.recordFailure("overflow", now.plusSeconds(600));
        assertEquals(2, attempts.size());
        assertFalse(attempts.containsKey(anotherKey));
        assertEquals(new LoginAttemptState(1, null), state(attempts.get(key)));
        assertEquals(new LoginAttemptState(1, null), state(attempts.entrySet().stream()
                .filter(entry -> !entry.getKey().equals(key)).findFirst().orElseThrow().getValue()));
    }

    private LoginAttemptState state(Object entry) {
        try {
            var accessor = entry.getClass().getDeclaredMethod("state");
            accessor.setAccessible(true);
            return (LoginAttemptState) accessor.invoke(entry);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private Map<?, ?> attempts(UnknownLoginAttemptTracker tracker) throws ReflectiveOperationException {
        var field = UnknownLoginAttemptTracker.class.getDeclaredField("attempts");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(tracker);
    }
}
