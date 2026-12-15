package jp.jobridge.attendance.service;

import java.time.*;
import java.util.Base64;
import jp.jobridge.attendance.model.*;
import jp.jobridge.attendance.repository.QrCredentialRepository.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static jp.jobridge.attendance.service.QrCredentialService.Decision.*;
import static jp.jobridge.attendance.repository.QrCredentialRepository.Operation.*;

class QrCredentialServiceTests {
    static final LocalDate DAY=LocalDate.of(2026,12,15);
    static final long NOW=DAY.atTime(15,0).atZone(ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli();
    static final String OLD=token(1), NEW=token(2);
    static String token(int value){byte[] b=new byte[32];b[0]=(byte)value;return Base64.getUrlEncoder().withoutPadding().encodeToString(b);}
    static final Active ACTIVE=new Active(9,1,new QrTokenGenerator().hash(OLD),NOW-1000);
    static User user(UserStatus status,LocalDate start,LocalDate end){return new User(1,"架空利用者",null,start,end,status,3,0,0);}
    static final User USER=user(UserStatus.ACTIVE,DAY.minusDays(1),null);
    final QrCredentialService svc=new QrCredentialService();
    @Test void issueHashOnly(){var p=svc.plan(ISSUE,USER,null,5,NOW,NEW);assertEquals(READY,p.decision());assertEquals(new QrTokenGenerator().hash(NEW),p.newHash());assertEquals(null,p.previous());assertFalse(p.toString().contains(NEW));assertEquals(3L,p.userVersion());assertEquals(5L,p.staffId());}
    @Test void existingActiveNoImplicitReissue(){assertEquals(ALREADY_ACTIVE,svc.plan(ISSUE,USER,ACTIVE,5,NOW,NEW).decision());}
    @Test void reissueBindsOldAndNew(){var p=svc.plan(REISSUE,USER,ACTIVE,5,NOW,NEW);assertEquals(READY,p.decision());assertEquals(ACTIVE,p.previous());assertNotEquals(ACTIVE.tokenHash(),p.newHash());assertEquals(REISSUE,p.operation());}
    @Test void reissueSameTokenRejected(){assertEquals(TOKEN_REUSED,svc.plan(REISSUE,USER,ACTIVE,5,NOW,OLD).decision());}
    @Test void reissueNoActive(){assertEquals(NO_ACTIVE,svc.plan(REISSUE,USER,null,5,NOW,NEW).decision());}
    @Test void revokeOnly(){var p=svc.plan(REVOKE,USER,ACTIVE,5,NOW,null);assertEquals(READY,p.decision());assertEquals(ACTIVE,p.previous());assertEquals(null,p.newHash());}
    @Test void revokeNoActive(){assertEquals(NO_ACTIVE,svc.plan(REVOKE,USER,null,5,NOW,null).decision());}
    @Test void suspendedAndBeforeStart(){for(var s:new UserStatus[]{UserStatus.ACTIVE,UserStatus.SUSPENDED})assertEquals(READY,svc.plan(ISSUE,user(s,DAY.plusDays(1),null),null,5,NOW,NEW).decision());}
    @Test void endedAndGraduatedCannotIssue(){for(var s:new UserStatus[]{UserStatus.ENDED,UserStatus.GRADUATED})assertEquals(INELIGIBLE,svc.plan(ISSUE,user(s,DAY,null),null,5,NOW,NEW).decision());}
    @Test void endedActiveAnomalyNoAutoRepair(){for(var s:new UserStatus[]{UserStatus.ENDED,UserStatus.GRADUATED})for(var op:Operation.values())assertEquals(INCONSISTENT,svc.plan(op,user(s,DAY,null),ACTIVE,5,NOW,op==REVOKE?null:NEW).decision());}
    @Test void pastEndCannotIssueOrReissue(){var u=user(UserStatus.ACTIVE,DAY.minusDays(2),DAY.minusDays(1));assertEquals(INELIGIBLE,svc.plan(ISSUE,u,null,5,NOW,NEW).decision());assertEquals(INELIGIBLE,svc.plan(REISSUE,u,ACTIVE,5,NOW,NEW).decision());}
    @Test void pastEndMayExplicitlyRevoke(){var u=user(UserStatus.ACTIVE,DAY.minusDays(2),DAY.minusDays(1));assertEquals(READY,svc.plan(REVOKE,u,ACTIVE,5,NOW,null).decision());}
    @Test void endDayInclusive(){assertEquals(READY,svc.plan(ISSUE,user(UserStatus.ACTIVE,DAY,DAY),null,5,NOW,NEW).decision());}
    @Test void wrongUserOrFutureCredential(){assertEquals(INCONSISTENT,svc.plan(REISSUE,USER,new Active(9,2,ACTIVE.tokenHash(),NOW-1),5,NOW,NEW).decision());assertEquals(INCONSISTENT,svc.plan(REISSUE,USER,new Active(9,1,ACTIVE.tokenHash(),NOW+1),5,NOW,NEW).decision());}
    @Test void malformedCommand(){assertEquals(INVALID_INPUT,svc.plan(ISSUE,USER,null,0,NOW,NEW).decision());assertEquals(INVALID_INPUT,svc.plan(ISSUE,USER,null,5,NOW,"bad").decision());assertEquals(INVALID_INPUT,svc.plan(REVOKE,USER,ACTIVE,5,NOW,NEW).decision());assertEquals(INVALID_INPUT,svc.plan(null,USER,null,5,NOW,NEW).decision());}
    @Test void rejectedPlanHasNoHash(){var p=svc.plan(ISSUE,USER,ACTIVE,5,NOW,NEW);assertEquals(null,p.newHash());assertEquals(null,p.previous());assertEquals(0L,p.userId());}
}
