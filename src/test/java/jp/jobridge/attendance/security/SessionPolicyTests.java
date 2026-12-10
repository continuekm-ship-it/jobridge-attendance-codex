package jp.jobridge.attendance.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.time.Instant;
import jp.jobridge.attendance.model.*;
class SessionPolicyTests {
private final SessionPolicy p = new SessionPolicy();
    private final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private SessionState s() { return new SessionState(1,StaffRole.STAFF,1,now,now,false); }
    private StaffAccount account(long id,StaffRole role,boolean active,long auth,boolean change) { return new StaffAccount(id,"fake","Synthetic","synthetic-hash",role,active,change,0,null,auth,1,0,0); }
    @Test void ut20WarningBoundary() { assertEquals(SessionPolicy.Result.ACTIVE,p.evaluate(s(),now.plusMillis(539999))); assertEquals(SessionPolicy.Result.WARNING,p.evaluate(s(),now.plusSeconds(540))); }
    @Test void ut21IdleBoundary() { assertEquals(SessionPolicy.Result.WARNING,p.evaluate(s(),now.plusMillis(599999))); assertEquals(SessionPolicy.Result.IDLE_EXPIRED,p.evaluate(s(),now.plusSeconds(600))); }
    @Test void ut22AbsoluteBoundary() {
        var recent=new SessionState(1,StaffRole.STAFF,1,now,now.plusSeconds(43199),false);
        assertEquals(SessionPolicy.Result.ACTIVE,p.evaluate(recent,now.plusMillis(43199999)));
        assertEquals(SessionPolicy.Result.ABSOLUTE_EXPIRED,p.evaluate(recent,now.plusSeconds(43200)));
    }
    @Test void ut23PollingDoesNotExtend() { assertEquals(s(),p.recordActivity(s(),now.plusSeconds(540),false)); }
    @Test void ut24ExplicitActivityExtendsIdleOnly() { var updated=p.recordActivity(s(),now.plusSeconds(540),true); assertEquals(now.plusSeconds(540),updated.lastActivityAt()); assertEquals(now,updated.authenticatedAt()); assertEquals(SessionPolicy.Result.ACTIVE,p.evaluate(updated,now.plusSeconds(600))); }
    @Test void ut25AuthVersion() { assertEquals(SessionPolicy.Result.AUTH_VERSION_CHANGED,p.evaluateAccount(s(),account(1,StaffRole.STAFF,true,2,false))); }
    @Test void ut26Disabled() { assertEquals(SessionPolicy.Result.ACCOUNT_DISABLED,p.evaluateAccount(s(),account(1,StaffRole.STAFF,false,1,false))); }
    @Test void ut35InvalidTime() { assertEquals(SessionPolicy.Result.INVALID_STATE,p.evaluate(s(),now.minusMillis(1))); assertThrows(IllegalArgumentException.class,()->new SessionState(1,StaffRole.STAFF,1,now,now.minusMillis(1),false)); }
    @Test void ut36NoRevival() { for(boolean explicit:new boolean[]{false,true}) { assertThrows(IllegalStateException.class,()->p.recordActivity(s(),now.plusSeconds(600),explicit)); assertThrows(IllegalStateException.class,()->p.recordActivity(s(),now.plusSeconds(43200),explicit)); } }
    @Test void ut37AccountMismatch() {
        assertEquals(SessionPolicy.Result.ACTIVE,p.evaluateAccount(s(),account(1,StaffRole.STAFF,true,1,false)));
        assertEquals(SessionPolicy.Result.ACCOUNT_MISMATCH,p.evaluateAccount(s(),account(2,StaffRole.STAFF,true,1,false)));
        assertEquals(SessionPolicy.Result.ACCOUNT_MISMATCH,p.evaluateAccount(s(),account(1,StaffRole.ADMIN,true,1,false)));
        assertEquals(SessionPolicy.Result.ACCOUNT_MISMATCH,p.evaluateAccount(s(),account(1,StaffRole.STAFF,true,1,true)));
    }
}
