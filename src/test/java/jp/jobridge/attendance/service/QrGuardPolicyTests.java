package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import jp.jobridge.attendance.model.QrTerminalGuard;
import static jp.jobridge.attendance.model.QrTerminalGuard.State.*;
import static jp.jobridge.attendance.service.QrGuardPolicy.*;
import jp.jobridge.attendance.service.QrRequestIdService.KeyMaterial;

class QrGuardPolicyTests {
    static final String F="b".repeat(64);
    static final String ID=new QrRequestIdService().issue(7,2,100,new KeyMaterial(1,new byte[32],true));
    static QrTerminalGuard ready(long v) { return new QrTerminalGuard(7,READY,null,null,null,null,100,v); }
    static QrTerminalGuard reserved() { return reserve(ready(1),ID,F,100); }
    @Test void hashDomainSeparated() { assertEquals(64,requestHash(ID).length()); assertNotEquals(ID,requestHash(ID)); assertThrows(IllegalArgumentException.class,()->requestHash("bad")); }
    @Test void reserveMatchesExactFence() { var g=reserved(); assertTrue(matches(g,RESERVED,2,ID,F)); assertFalse(matches(g,RESERVED,3,ID,F)); assertFalse(matches(g,PROCESSING,2,ID,F)); assertFalse(matches(g,RESERVED,2,ID,"c".repeat(64))); }
    @Test void doubleReserveDenied() { assertThrows(IllegalArgumentException.class,()->reserve(reserved(),ID,F,101)); }
    @Test void noDirectProcessFromReady() { assertThrows(IllegalArgumentException.class,()->process(ready(1),100)); }
    @Test void deadlineExclusive() { assertTrue(withinNew(reserved(),30099)); assertFalse(withinNew(reserved(),30100)); assertThrows(IllegalArgumentException.class,()->process(reserved(),30100)); }
    @Test void clockRollbackDenied() { assertFalse(withinNew(reserved(),99)); assertThrows(IllegalArgumentException.class,()->process(reserved(),99)); }
    @Test void processPreservesReservation() { var g=process(reserved(),101); assertEquals(PROCESSING,g.state()); assertEquals(3L,g.version()); assertEquals(Long.valueOf(100),g.pendingSinceEpochMs()); assertEquals(F,g.pendingFingerprint()); }
    @Test void resultRequiresProcessing() { assertThrows(IllegalArgumentException.class,()->result(reserved(),101)); }
    @Test void resultRechecksDeadline() { assertThrows(IllegalArgumentException.class,()->result(process(reserved(),101),30100)); }
    @Test void ackClearsOnlyResultState() { var g=release(result(process(reserved(),101),102),3102); assertEquals(READY,g.state()); assertEquals(5L,g.version()); assertNull(g.pendingRequestHash()); assertNull(g.pendingFingerprint()); assertNull(g.pendingSinceEpochMs()); }
    @Test void noAckFromReservedOrProcessing() { assertThrows(IllegalArgumentException.class,()->release(reserved(),3100)); assertThrows(IllegalArgumentException.class,()->release(process(reserved(),101),3100)); }
    @Test void exhaustedVersionStopsBeforeReserve() { assertThrows(IllegalArgumentException.class,()->reserve(ready(Long.MAX_VALUE-4),ID,F,100)); }
    @Test void reconcileNotNormal() { assertThrows(IllegalArgumentException.class,()->reconciled(ready(1),100)); assertEquals(READY,reconciled(QrTerminalGuard.initial(7,100),101).state()); }
    @Test void missingContextDenied() { assertFalse(safe(null,7)); }
}
