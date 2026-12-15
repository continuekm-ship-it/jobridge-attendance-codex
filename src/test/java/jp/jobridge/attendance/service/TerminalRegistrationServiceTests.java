package jp.jobridge.attendance.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.repository.TerminalRepository.*;
import static jp.jobridge.attendance.service.TerminalRegistrationService.Decision.*;
import jp.jobridge.attendance.model.Terminal;

class TerminalRegistrationServiceTests {
    private static final long NOW=1_800_000_000_000L;
    private static final String TOKEN="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String OTHER="AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private final TerminalAuthenticationService auth=new TerminalAuthenticationService();
    private final TerminalRegistrationService service=new TerminalRegistrationService();
    private final AdminSnapshot admin=new AdminSnapshot(5,2,true);
    private Intent intent(Operation op,long id,long version){return new Intent(op,5,2,id,version,"入口端末");}
    private Terminal row(long version,boolean active){return new Terminal(8,"入口端末",auth.hash(TOKEN),active,NOW,NOW+TerminalAuthenticationService.LIFETIME_MS,5,active?null:NOW,active?null:5L,version);}
    @Test void qrT13Register(){var p=service.plan(intent(Operation.REGISTER,0,0),admin,null,NOW,TOKEN);assertEquals(READY,p.decision());assertEquals(1L,p.newVersion());assertEquals(Long.valueOf(NOW+TerminalAuthenticationService.LIFETIME_MS),p.expiresAt());assertEquals(auth.hash(TOKEN),p.newHash());}
    @Test void qrT14Denied(){assertEquals(DENIED,service.plan(intent(Operation.REGISTER,0,0),new AdminSnapshot(5,2,false),null,NOW,TOKEN).decision());}
    @Test void qrT13StaleAdministrator(){assertEquals(DENIED,service.plan(intent(Operation.REGISTER,0,0),new AdminSnapshot(5,3,true),null,NOW,TOKEN).decision());}
    @Test void qrT67SameMillisecondNewGeneration(){var p=service.plan(intent(Operation.REISSUE,8,2),admin,row(2,true),NOW,OTHER);assertEquals(READY,p.decision());assertEquals(3L,p.newVersion());assertEquals(8L,p.previous().id());}
    @Test void qrT67RejectStaleVersion(){assertEquals(STALE_OR_MISSING,service.plan(intent(Operation.REISSUE,8,1),admin,row(2,true),NOW,OTHER).decision());}
    @Test void qrT67RejectOtherTerminal(){assertEquals(STALE_OR_MISSING,service.plan(intent(Operation.REISSUE,9,2),admin,row(2,true),NOW,OTHER).decision());}
    @Test void qrT21ExplicitReissueRevoked(){assertEquals(READY,service.plan(intent(Operation.REISSUE,8,2),admin,row(2,false),NOW,OTHER).decision());}
    @Test void qrT21RevokeNoNewHash(){var p=service.plan(intent(Operation.REVOKE,8,2),admin,row(2,true),NOW,null);assertEquals(READY,p.decision());assertEquals(3L,p.newVersion());assertTrue(p.newHash()==null&&p.expiresAt()==null);}
    @Test void qrT21AlreadyRevoked(){assertEquals(ALREADY_REVOKED,service.plan(intent(Operation.REVOKE,8,2),admin,row(2,false),NOW,null).decision());}
    @Test void qrT18ReuseTokenRejected(){assertEquals(TOKEN_REUSED,service.plan(intent(Operation.REISSUE,8,2),admin,row(2,true),NOW,TOKEN).decision());}
    @Test void preT02VersionOverflow(){assertEquals(STALE_OR_MISSING,service.plan(intent(Operation.REISSUE,8,Long.MAX_VALUE),admin,row(Long.MAX_VALUE,true),NOW,OTHER).decision());}
    @Test void qrT19ExpiryOverflow(){assertEquals(CLOCK_INVALID,service.plan(intent(Operation.REGISTER,0,0),admin,null,Long.MAX_VALUE,TOKEN).decision());}
    @Test void qrT19ClockBeforeIssue(){assertEquals(CLOCK_INVALID,service.plan(intent(Operation.REISSUE,8,2),admin,row(2,true),NOW-1,OTHER).decision());}
    @Test void qrT18RedactedPlan(){var p=service.plan(intent(Operation.REGISTER,0,0),admin,null,NOW,TOKEN);assertFalse(p.toString().contains(TOKEN));assertFalse(p.toString().contains(p.newHash()));}
}
