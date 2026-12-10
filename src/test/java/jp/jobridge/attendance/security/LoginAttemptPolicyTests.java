package jp.jobridge.attendance.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import jp.jobridge.attendance.model.LoginAttemptState;
class LoginAttemptPolicyTests {
private final LoginAttemptPolicy p = new LoginAttemptPolicy();
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private LoginAttemptState locked() { return new LoginAttemptState(5,now.plusSeconds(300)); }
    @Test void ut14FirstFourFailures() {
        var s = new LoginAttemptState(0,null);
        for(int i=1;i<=4;i++) { s=p.onFailure(s,now); assertEquals(i,s.failedCount()); assertNull(s.lockedUntil()); assertFalse(p.isLocked(s,now)); }
    }
    @Test void ut15FifthFailure() { assertEquals(locked(),p.onFailure(new LoginAttemptState(4,null),now)); assertTrue(p.isLocked(locked(),now)); }
    @Test void ut16NoExtensionOrSuccessUnlock() { assertEquals(locked(),p.onFailure(locked(),now.plusSeconds(1))); assertEquals(locked(),p.onSuccess(locked(),now.plusSeconds(1))); }
    @Test void ut17BeforeExpiry() { assertTrue(p.isLocked(locked(),now.plusMillis(299999))); }
    @Test void ut18AtExpiry() { assertFalse(p.isLocked(locked(),now.plusSeconds(300))); assertEquals(new LoginAttemptState(1,null),p.onFailure(locked(),now.plusSeconds(300))); }
    @Test void ut19SuccessResets() { assertEquals(new LoginAttemptState(0,null),p.onSuccess(new LoginAttemptState(4,null),now)); assertEquals(new LoginAttemptState(0,null),p.onSuccess(locked(),now.plusSeconds(300))); }
}
