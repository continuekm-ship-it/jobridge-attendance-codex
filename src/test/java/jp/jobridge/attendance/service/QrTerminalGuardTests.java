package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import jp.jobridge.attendance.model.QrTerminalGuard;
import static jp.jobridge.attendance.model.QrTerminalGuard.State.*;
import static jp.jobridge.attendance.model.QrTerminalGuard.Reason.*;

class QrTerminalGuardTests {
    static final String H="a".repeat(64), F="b".repeat(64);
    @Test void initialIsBlocked() { var g=QrTerminalGuard.initial(7,10); assertEquals(BLOCKED,g.state()); assertEquals(INITIAL,g.stopReason()); assertEquals(1L,g.version()); }
    @Test void readyCannotHavePending() { assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,READY,H,F,9L,null,10,1)); }
    @Test void pendingStatesRequireTrio() { for(var s:new QrTerminalGuard.State[]{RESERVED,PROCESSING,RESULT_READY}) assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,s,null,null,null,null,10,1)); }
    @Test void partialBlockedPendingRejected() { assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,BLOCKED,H,null,null,UNCERTAIN,10,1)); }
    @Test void blockedRequiresReason() { assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,BLOCKED,null,null,null,null,10,1)); }
    @Test void otherStatesRejectReason() { assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,RESERVED,H,F,9L,UNCERTAIN,10,1)); }
    @Test void malformedHashRejected() { for(String h:new String[]{"",H.toUpperCase(),H+"a"}) assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,RESERVED,h,F,9L,null,10,1)); }
    @Test void futurePendingRejected() { assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,RESERVED,H,F,11L,null,10,1)); }
    @Test void negativeClockRejected() { assertThrows(IllegalArgumentException.class,()->QrTerminalGuard.initial(7,-1)); }
    @Test void invalidIdentityRejected() { assertThrows(IllegalArgumentException.class,()->QrTerminalGuard.initial(0,10)); }
    @Test void zeroVersionRejected() { assertThrows(IllegalArgumentException.class,()->new QrTerminalGuard(7,READY,null,null,null,null,10,0)); }
    @Test void blockedPreservesPendingAndRedacts() { var g=new QrTerminalGuard(7,BLOCKED,H,F,9L,UNCERTAIN,10,2); assertEquals(H,g.pendingRequestHash()); assertFalse(g.toString().contains(H)); assertFalse(g.toString().contains(F)); }
}
