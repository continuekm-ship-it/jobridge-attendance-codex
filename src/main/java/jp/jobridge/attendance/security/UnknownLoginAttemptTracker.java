package jp.jobridge.attendance.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import jp.jobridge.attendance.model.LoginAttemptState;

public final class UnknownLoginAttemptTracker {
    private static final Duration TTL = Duration.ofMinutes(10);
    private final Map<String, Entry> attempts = new HashMap<>();
    private final LoginAttemptPolicy policy = new LoginAttemptPolicy();
    private final SecretKeySpec key;

    public UnknownLoginAttemptTracker() {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        key = new SecretKeySpec(secret, "HmacSHA256");
    }

    public synchronized void recordFailure(String loginId, Instant now) {
        attempts.values().removeIf(entry -> !policy.isLocked(entry.state(), now)
                && !now.isBefore(entry.lastRequest().plus(TTL)));
        String id = keyFor(loginId);
        Entry entry = attempts.get(id);
        if (entry == null && attempts.size() >= 1024) return;
        if (entry != null && policy.isLocked(entry.state(), now)) return;
        LoginAttemptState state = entry == null ? new LoginAttemptState(0, null) : entry.state();
        attempts.put(id, new Entry(policy.onFailure(state, now), now));
    }

    private String keyFor(String loginId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return Base64.getEncoder().encodeToString(mac.doFinal(loginId.getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("LOGIN_TRACKING_FAILURE");
        }
    }

    private record Entry(LoginAttemptState state, Instant lastRequest) {}
}
