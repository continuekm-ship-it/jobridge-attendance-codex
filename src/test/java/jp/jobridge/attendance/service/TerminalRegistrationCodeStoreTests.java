package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.repository.TerminalRepository.*;
import static jp.jobridge.attendance.service.TerminalRegistrationCodeStore.Status.*;
import java.util.concurrent.*;

class TerminalRegistrationCodeStoreTests {
    private static final long NOW=1_800_000_000_000L;
    private static final AdminSnapshot ADMIN=new AdminSnapshot(5,2,true);
    private static final Intent NEW=new Intent(Operation.REGISTER,5,2,0,0,"入口端末");
    private TerminalRegistrationCodeStore store=new TerminalRegistrationCodeStore();
    private String issue(){var i=store.issue(NEW,ADMIN,NOW);assertEquals(ISSUED,i.status());return i.code();}
    private TerminalRegistrationCodeStore.Claim claim(){return store.claim(issue(),NEW,ADMIN,NOW).claim();}
    @Test void qrT15CanonicalCode(){var i=store.issue(NEW,ADMIN,NOW);assertEquals(ISSUED,i.status());assertTrue(new QrTokenGenerator().validateFormat(i.code()));assertFalse(i.toString().contains(i.code()));}
    @Test void qrT16LastMillisecond(){assertEquals(CLAIMED,store.claim(issue(),NEW,ADMIN,NOW+599999).status());}
    @Test void qrT16ExactExpiry(){assertEquals(INVALID_OR_EXPIRED,store.claim(issue(),NEW,ADMIN,NOW+600000).status());}
    @Test void qrT14NonAdmin(){assertEquals(DENIED,store.issue(NEW,new AdminSnapshot(5,2,false),NOW).status());}
    @Test void qrT13DifferentAdministrator(){assertEquals(DENIED,store.claim(issue(),NEW,new AdminSnapshot(6,2,true),NOW).status());}
    @Test void qrT13ChangedAuthVersion(){assertEquals(DENIED,store.claim(issue(),NEW,new AdminSnapshot(5,3,true),NOW).status());}
    @Test void qrT15DifferentTarget(){assertEquals(INVALID_OR_EXPIRED,store.claim(issue(),new Intent(Operation.REGISTER,5,2,0,0,"別端末"),ADMIN,NOW).status());}
    @Test void qrT15MalformedCode(){issue();assertEquals(INVALID_OR_EXPIRED,store.claim("bad",NEW,ADMIN,NOW).status());}
    @Test void qrT15SingleClaim(){String c=issue();assertEquals(CLAIMED,store.claim(c,NEW,ADMIN,NOW).status());assertEquals(BUSY,store.claim(c,NEW,ADMIN,NOW).status());}
    @Test void qrT17ConcurrentClaim() throws Exception {
        String c=issue();var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{Callable<TerminalRegistrationCodeStore.Status> task=()->{if(!start.await(5,TimeUnit.SECONDS))throw new IllegalStateException("START_TIMEOUT");return store.claim(c,NEW,ADMIN,NOW).status();};var a=pool.submit(task);var b=pool.submit(task);start.countDown();var x=a.get(5,TimeUnit.SECONDS);var y=b.get(5,TimeUnit.SECONDS);assertTrue((x==CLAIMED&&y==BUSY)||(x==BUSY&&y==CLAIMED));}finally{pool.shutdownNow();}
    }
    @Test void qrT15ConsumedAfterCommit(){String c=issue();var h=store.claim(c,NEW,ADMIN,NOW).claim();assertEquals(COMPLETED,store.complete(h,new WriteResult(Outcome.COMMITTED,8L,1L)));assertEquals(INVALID_OR_EXPIRED,store.claim(c,NEW,ADMIN,NOW).status());}
    @Test void qrT15RollbackDoesNotRevive(){String c=issue();var h=store.claim(c,NEW,ADMIN,NOW).claim();assertEquals(NOT_COMMITTED,store.complete(h,new WriteResult(Outcome.ROLLED_BACK,null,null)));assertEquals(INVALID_OR_EXPIRED,store.claim(c,NEW,ADMIN,NOW).status());}
    @Test void qrT74UnknownCloses(){var h=claim();assertEquals(UNKNOWN,store.markUnknown(h));assertEquals(CLOSED,store.issue(NEW,ADMIN,NOW+1).status());}
    @Test void qrT74WrongCommitCloses(){var h=claim();assertEquals(UNKNOWN,store.complete(h,new WriteResult(Outcome.COMMITTED,8L,2L)));assertEquals(CLOSED,store.issue(NEW,ADMIN,NOW).status());}
    @Test void qrT16ClockRollbackCloses(){issue();assertEquals(CLOSED,store.issue(NEW,ADMIN,NOW-1).status());assertEquals(CLOSED,store.issue(NEW,ADMIN,NOW+1).status());}
    @Test void qrT17ExpiredClaimNotAutoReleased(){var h=claim();assertFalse(store.validForWrite(h,ADMIN,NOW+600000));assertEquals(BUSY,store.issue(NEW,ADMIN,NOW+600000).status());}
    @Test void qrT14WriteRecheck(){var h=claim();assertFalse(store.validForWrite(h,new AdminSnapshot(5,2,false),NOW));assertFalse(store.validForWrite(h,ADMIN,NOW));}
    @Test void qrT15OtherStoreCannotUseClaim(){var h=claim();assertFalse(new TerminalRegistrationCodeStore().validForWrite(h,ADMIN,NOW));}
    @Test void qrT16ExpiryOverflowCloses(){assertEquals(CLOSED,store.issue(NEW,ADMIN,Long.MAX_VALUE).status());}
}
